package com.coding.assistant.agent

import com.coding.assistant.ai.FunctionCall
import com.coding.assistant.ai.ModelReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class FunctionCallingInterpreter {
    sealed class ParseResult {
        data class FunctionCallDetected(val calls: List<FunctionCall>, val prose: String) : ParseResult()
        data class TextOnly(val text: String) : ParseResult()
        data class Malformed(val prose: String) : ParseResult()
    }

    private class Found(val start: Int, val end: Int, val name: String, val args: String)

    fun read(reply: ModelReply): ParseResult {
        if (reply.calls.isEmpty()) return parse(reply.content)
        val calls = reply.calls.mapIndexed { i, call ->
            val whole = call.name != CutOffWrite.TOOL || objectOf(call.arguments) != null
            FunctionCall("call_$i", call.name, (if (whole) null else CutOffWrite.repair(call.arguments)) ?: call.arguments.ifBlank { "{}" })
        }
        return ParseResult.FunctionCallDetected(calls, clean(reply.content))
    }

    fun parse(text: String): ParseResult {
        val found = listOf(::parameterCalls, ::jsonCalls, ::taggedCalls)
            .map { it(text) }
            .filter { it.isNotEmpty() }
            .minByOrNull { it.first().start }
            ?: salvage(text)
        if (found.isNotEmpty()) {
            val calls = found.distinctBy { it.name + "|" + canonical(it.args) }
                .map { FunctionCall(id = "call_${it.start}", name = it.name, arguments = it.args) }
            return ParseResult.FunctionCallDetected(calls, proseWithout(text, found))
        }
        val start = callStart.find(text) ?: return ParseResult.TextOnly(text)
        val prose = clean(text.substring(0, start.range.first))
        val rest = text.substring(start.range.first)
        val saved = if (pendingTool(rest) == CutOffWrite.TOOL) CutOffWrite.repair(rest) else null
        return if (saved == null) ParseResult.Malformed(prose)
        else ParseResult.FunctionCallDetected(listOf(FunctionCall("call_${start.range.first}", CutOffWrite.TOOL, saved)), prose)
    }

    fun visiblePart(partial: String): String {
        val cut = callStart.find(partial)?.range?.first ?: openTail.find(partial)?.range?.first ?: return partial
        return clean(partial.substring(0, cut))
    }

    fun pendingTool(partial: String): String? = pendingName.find(partial)?.groupValues?.get(1)

    private fun proseWithout(text: String, found: List<Found>): String {
        val out = StringBuilder()
        var from = 0
        for (call in found) {
            out.append(text, from, call.start)
            from = call.end
        }
        return clean(out.append(text, from, text.length).toString())
    }

    private fun clean(text: String): String =
        text.replace(emptyFence, "").replace(callTag, "").replace(openFence, "").trim()

    private fun canonical(args: String): String =
        objectOf(args)?.entries?.sortedBy { it.key }?.joinToString(",") { "${it.key}=${it.value}" } ?: args.trim()

    private fun jsonCalls(text: String): List<Found> {
        val out = ArrayList<Found>()
        var from = 0
        while (true) {
            val match = jsonStart.find(text, from) ?: return out
            val start = match.range.first
            val read = readObject(text, start)
            val call = read?.let { (json, end) -> objectOf(json)?.let { toCall(it, start, end) } }
            if (call != null) out += call
            from = if (call != null) call.end else start + 1
        }
    }

    private fun toCall(obj: JsonObject, start: Int, end: Int): Found? {
        val holder = obj["function"] as? JsonObject ?: obj
        val named = holder["function"] ?: holder["tool"]
        val name = ((named ?: holder["name"]) as? JsonPrimitive)?.content ?: return null
        val raw = argumentKeys.firstNotNullOfOrNull { holder[it] }
        val args = when {
            raw is JsonObject -> raw.toString()
            raw is JsonPrimitive && raw.isString -> raw.content.takeIf { objectOf(it) != null } ?: return null
            raw == null && named != null -> "{}"
            else -> return null
        }
        return Found(start, end, name, args)
    }

    private fun taggedCalls(text: String): List<Found> {
        val out = ArrayList<Found>()
        var from = 0
        while (true) {
            val match = taggedStart.find(text, from) ?: return out
            val brace = text.indexOf('{', match.range.last)
            val read = readObject(text, brace)
            if (read == null || objectOf(read.first) == null) {
                from = match.range.last + 1
                continue
            }
            var end = read.second
            taggedEnd.find(text, end)?.takeIf { it.range.first == end }?.let { end = it.range.last + 1 }
            out += Found(match.range.first, end, match.groupValues[1], read.first)
            from = end
        }
    }

    private fun parameterCalls(text: String): List<Found> {
        val starts = functionStart.findAll(text).toList()
        return starts.mapIndexedNotNull { i, start ->
            val from = start.range.last + 1
            val limit = starts.getOrNull(i + 1)?.range?.first ?: text.length
            val close = functionEnd.find(text, from)?.takeIf { it.range.first < limit }
            val body = text.substring(from, close?.range?.first ?: limit)
            val values = parameter.findAll(body).associate { it.groupValues[1] to parameterValue(it.groupValues[2]) }
            val rest = body.replace(parameter, "").trim()
            val args = when {
                rest.isEmpty() && (close != null || values.isNotEmpty()) -> JsonObject(values)
                values.isEmpty() -> objectOf(rest) ?: return@mapIndexedNotNull null
                else -> return@mapIndexedNotNull null
            }
            Found(start.range.first, close?.range?.last?.plus(1) ?: limit, start.groupValues[1], args.toString())
        }
    }

    private fun parameterValue(raw: String): JsonPrimitive {
        val framed = raw.length > 1 && raw.first() == '\n' && raw.last() == '\n'
        return JsonPrimitive(if (framed) raw.substring(1, raw.length - 1) else raw)
    }

    private fun readObject(text: String, start: Int): Pair<String, Int>? {
        if (start !in text.indices || text[start] != '{') return null
        val out = StringBuilder()
        var depth = 0
        var i = start
        while (i < text.length) {
            val c = text[i]
            val special = if (c == '<') quoteToken.matchAt(text, i) else null
            when {
                special != null -> {
                    val open = special.range.last + 1
                    val close = quoteToken.find(text, open) ?: return null
                    out.append(JsonPrimitive(text.substring(open, close.range.first)).toString())
                    i = close.range.last + 1
                    continue
                }
                c == '"' -> {
                    i = copyString(text, i, out) ?: return null
                    continue
                }
                c == '<' -> {
                    val tag = strayTag.matchAt(text, i) ?: return null
                    i = tag.range.last + 1
                    continue
                }
                c.isLetter() || c == '_' -> {
                    val word = bareWord.matchAt(text, i) ?: return null
                    val literal = word.value == "true" || word.value == "false" || word.value == "null"
                    out.append(if (literal) word.value else JsonPrimitive(word.value).toString())
                    i = word.range.last + 1
                    continue
                }
                c == '{' || c == '[' -> depth++
                c == '}' || c == ']' -> depth--
            }
            out.append(c)
            i++
            if (depth == 0) return out.toString() to i
        }
        return null
    }

    private fun copyString(text: String, start: Int, out: StringBuilder): Int? {
        out.append('"')
        var i = start + 1
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    out.append('"')
                    return i + 1
                }
                c == '\\' && i + 1 < text.length -> {
                    if (text[i + 1] in ESCAPABLE) out.append(c).append(text[i + 1])
                    else out.append("\\\\").append(text[i + 1])
                    i++
                }
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                else -> out.append(c)
            }
            i++
        }
        return null
    }

    private fun salvage(text: String): List<Found> {
        val start = Regex("""\{\s*"function"\s*:\s*"([^"]+)"""").find(text) ?: return emptyList()
        val body = text.substring(start.range.first).replace(trailingNoise, "")
        val args = LinkedHashMap<String, JsonPrimitive>()
        for (key in salvageKeys) {
            Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"\s*(?:,\s*"\w+"\s*:|\})""").find(body)
                ?.let { args[key] = JsonPrimitive(unescape(it.groupValues[1])) }
        }
        Regex(""""content"\s*:\s*"(.*)"\s*\}\s*\}$""", RegexOption.DOT_MATCHES_ALL).find(body)
            ?.let { args["content"] = JsonPrimitive(unescape(it.groupValues[1])) }
        val name = start.groupValues[1]
        val needed = salvageable[name] ?: return emptyList()
        if (!args.keys.containsAll(needed)) return emptyList()
        return listOf(Found(start.range.first, text.length, name, JsonObject(args).toString()))
    }

    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '\\' || i + 1 >= text.length) {
                append(c)
                i++
                continue
            }
            when (val n = text[i + 1]) {
                'n' -> append('\n')
                't' -> append('\t')
                'r' -> append('\r')
                'b' -> append('\b')
                '"', '\\', '/' -> append(n)
                'u' -> {
                    val code = text.substring(i + 2, minOf(i + 6, text.length)).toIntOrNull(16)
                    if (code != null) {
                        append(code.toChar())
                        i += 4
                    } else append("\\u")
                }
                else -> append('\\').append(n)
            }
            i += 2
        }
    }

    private fun objectOf(text: String): JsonObject? = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private companion object {
        const val ESCAPABLE = "\"\\/bfnrtu"
        val json = Json { ignoreUnknownKeys = true }
        val argumentKeys = listOf("args", "arguments", "parameters")
        val jsonStart = Regex("""\{\s*"(?:function|tool|name|type)"\s*:""")
        val taggedStart = Regex(
            """(?:<\|?/?(?:tool_call|tool_code|function_call|tool)[^>{]*>|(?m:^)\s*call\s*:)\s*(?:call\s*:)?\s*([A-Za-z_]\w*)\s*\(?\s*(?=\{)""",
        )
        val taggedEnd = Regex("""\s*\)?\s*(?:<[/|]?(?:tool_call|tool_code|function_call|tool)\|?>)?""")
        val callStart = Regex("""\{\s*"(?:function|tool)"\s*:\s*["{]|<\|?(?:tool_call|tool_code|function_call)\b|<function=""")
        val openTail = Regex("""(?:```(?:json)?\s*)?\{\s*(?:"(?:\w*"?\s*:?\s*)?)?$|<\|?\w*=?$""")
        val functionStart = Regex("""(?:<tool_call>\s*)?<function=\s*"?([\w.-]+)"?\s*>""")
        val functionEnd = Regex("""</function>(?:\s*</tool_call>)?|</tool_call>""")
        val parameter = Regex("""<parameter=\s*"?([\w.-]+)"?\s*>(.*?)</parameter>""", RegexOption.DOT_MATCHES_ALL)
        val pendingName = Regex("""(?:<function=\s*"?|\{\s*"(?:function|tool)"\s*:\s*")([\w.-]+)["\s>]""")
        val callTag = Regex("""<\|?/?(?:tool_call|tool_code|function_call)\|?>""")
        val emptyFence = Regex("""```(?:json|tool_code|tool_call)?\s*```""")
        val openFence = Regex("""```(?:json|tool_code|tool_call)?\s*$""")
        val quoteToken = Regex("""<\|?\s*["'`]\s*\|?>""")
        val strayTag = Regex("""</?\|?[A-Za-z_][A-Za-z0-9_ ]*\|?>""")
        val bareWord = Regex("""[A-Za-z_][\w./-]*""")
        val trailingNoise = Regex("""(?:\s|```|<\|?/?\w+\|?>)+$""")
        val salvageKeys = listOf("filePath", "query", "command", "findText", "replaceText", "findRegex", "replaceString")
        val salvageable = mapOf(
            "write_file" to setOf("filePath", "content"),
            "read_file" to setOf("filePath"),
            "run_shell_command" to setOf("command"),
            "execute_web_research" to setOf("query"),
            "search_workspace" to setOf("query"),
        )
    }
}
