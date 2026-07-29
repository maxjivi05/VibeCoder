package com.coding.assistant.agent

import com.coding.assistant.ai.FunctionCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject

class FunctionCallingInterpreter {
    sealed class ParseResult {
        data class FunctionCallDetected(val calls: List<FunctionCall>) : ParseResult()
        data class TextOnly(val text: String) : ParseResult()
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): ParseResult {
        val phases: List<(String) -> List<FunctionCall>> = listOf(
            ::findRawJsonObjects,
            ::findGemmaToolCalls,
            ::findXmlStyleCalls,
            ::findOpenAiStyle,
            ::findMarkdownBlocks,
            ::findBrokenStringCalls,
            ::findJunkTokenCalls,
        )
        for (phase in phases) {
            val calls = phase(text)
            if (calls.isNotEmpty()) {
                val deduped = calls.distinctBy { it.name + "|" + canonicalArgs(it.arguments) }
                return ParseResult.FunctionCallDetected(deduped)
            }
        }
        return ParseResult.TextOnly(text)
    }

    fun stripCallSyntax(text: String): String {
        var s = text
        s = s.replace(Regex("""```(?:json)?\s*\{[^`]*?"(?:function|name)"\s*:[^`]*?```""",
            setOf(RegexOption.DOT_MATCHES_ALL)), "")
        s = s.replace(Regex("""<function_call>.*?</function_call>""",
            setOf(RegexOption.DOT_MATCHES_ALL)), "")
        for (marker in listOf(""""function"\s*:""", """"name"\s*:\s*"[^"]+"\s*,\s*"arguments"""")) {
            while (true) {
                val m = Regex(marker).find(s) ?: break
                val open = s.lastIndexOf('{', m.range.first).takeIf { it >= 0 } ?: break
                val close = findMatchingBrace(s, open) ?: break
                s = s.removeRange(open, close + 1)
            }
        }
        s = s.replace(Regex("""<\|?/?(?:tool_call|tool_code|function_call|tool)[^>]*\|?>""" +
            """\s*(?:call\s*:)?\s*\w*\s*\(?\s*""", RegexOption.DOT_MATCHES_ALL), "")
        return s.trim()
    }

    private fun canonicalArgs(args: String): String = try {
        json.parseToJsonElement(args).jsonObject.entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
    } catch (_: Exception) { args.trim() }

    private fun findRawJsonObjects(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val regex = Regex("""\{\s*"function"\s*:""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(text)) {
            val start = match.range.first
            val end = findMatchingBrace(text, start) ?: continue
            parseJsonFunctionCall(text.substring(start, end + 1), start)?.let { out.add(it) }
        }
        return out
    }

    private fun findMarkdownBlocks(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val fenceRegex = Regex("""```(?:json)?\s*\n?\s*(?=\{)""")
        for (match in fenceRegex.findAll(text)) {
            val start = text.indexOf('{', match.range.last)
            if (start < 0) continue
            val end = findMatchingBrace(text, start) ?: continue
            val snippet = text.substring(start, end + 1)
            val call = parseJsonFunctionCall(snippet, start)
                ?: parseOpenAiObject(snippet, start)
            if (call != null) out.add(call)
        }
        return out
    }

    private fun findXmlStyleCalls(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val xmlRegex = Regex(
            """<function_call>\s*(\w+)\s*\(\s*(\{.*?\})\s*\)\s*</function_call>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.MULTILINE),
        )
        for (match in xmlRegex.findAll(text)) {
            val argsStr = match.groupValues[2]
            if (!isValidJsonObject(argsStr)) continue
            out.add(
                FunctionCall(
                    id = "xml_${match.range.first}",
                    name = match.groupValues[1],
                    arguments = argsStr,
                )
            )
        }
        return out
    }

    private fun findOpenAiStyle(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val regex = Regex("""\{\s*"name"\s*:""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(text)) {
            val start = match.range.first
            val end = findMatchingBrace(text, start) ?: continue
            parseOpenAiObject(text.substring(start, end + 1), start)?.let { out.add(it) }
        }
        return out
    }

    private fun parseOpenAiObject(snippet: String, start: Int): FunctionCall? = try {
        val obj = json.parseToJsonElement(snippet).jsonObject
        val name = obj["name"]?.jsonPrimitive?.content
        val raw = obj["arguments"]
        if (name == null || raw == null) null
        else {
            val prim = runCatching { raw.jsonPrimitive }.getOrNull()
            val arguments = if (prim != null && prim.isString) prim.content else raw.toString()
            FunctionCall(id = "openai_$start", name = name, arguments = arguments)
        }
    } catch (_: Exception) { null }

    private fun findGemmaToolCalls(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val regex = Regex("""<\|tool_call\|>\s*(\w+)\s*\(\s*(?=\{)""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(text)) {
            val start = text.indexOf('{', match.range.last)
            if (start < 0) continue
            val end = findMatchingBrace(text, start) ?: continue
            val argsStr = text.substring(start, end + 1)
            if (!isValidJsonObject(argsStr)) continue
            out.add(
                FunctionCall(
                    id = "gemma_${match.range.first}",
                    name = match.groupValues[1],
                    arguments = argsStr,
                )
            )
        }
        return out
    }

    private fun findBrokenStringCalls(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val regex = Regex("""\{\s*"function"\s*:""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(text)) {
            parseBrokenStringCall(text, match.range.first)?.let { out.add(it) }
        }
        return out
    }

    private fun parseBrokenStringCall(text: String, start: Int): FunctionCall? {
        val slice = text.substring(start)
        val name = Regex(""""function"\s*:\s*"([^"]+)"""").find(slice)?.groupValues?.get(1) ?: return null
        val argMap = LinkedHashMap<String, String>()
        for (key in listOf("filePath", "query", "command", "findRegex", "replaceString")) {
            Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(slice)
                ?.let { argMap[key] = unescapeJson(it.groupValues[1]) }
        }
        val content = Regex(""""content"\s*:\s*"(.*)"\s*}\s*}""", RegexOption.DOT_MATCHES_ALL).find(slice)
            ?: Regex(""""content"\s*:\s*"(.*)"\s*}""", RegexOption.DOT_MATCHES_ALL).find(slice)
        content?.let { argMap["content"] = unescapeJson(it.groupValues[1]) }
        if (argMap.isEmpty()) return null
        return FunctionCall(id = "salvage_$start", name = name, arguments = buildArgsJson(argMap))
    }

    private fun unescapeJson(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> append('\n'); 't' -> append('\t'); 'r' -> append('\r')
                    '"' -> append('"'); '\\' -> append('\\'); '/' -> append('/')
                    'b' -> append('\b')
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        hex.toIntOrNull(16)?.let { append(it.toChar()); i += 4 }
                    }
                    else -> { append('\\'); append(n) }
                }
                i += 2
            } else { append(c); i++ }
        }
    }

    private fun buildArgsJson(m: Map<String, String>): String = buildString {
        append('{')
        m.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) append(',')
            append('"').append(k).append("\":")
            append(kotlinx.serialization.json.JsonPrimitive(v).toString())
        }
        append('}')
    }

    private fun findJunkTokenCalls(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        val head = Regex(
            """(?:<\|?/?(?:tool_call|tool_code|function_call|tool)[^>]*\|?>|\bcall\s*:)\s*""" +
                """(?:call\s*:)?\s*([A-Za-z_]\w*)\s*\(?\s*(?=\{)""",
            RegexOption.DOT_MATCHES_ALL,
        )
        for (m in head.findAll(text)) {
            val braceStart = text.indexOf('{', m.range.last)
            if (braceStart < 0) continue
            val braceEnd = findMatchingBrace(text, braceStart) ?: continue
            val argsJson = normalizeArgs(text.substring(braceStart, braceEnd + 1)) ?: continue
            out.add(FunctionCall(id = "junk_${m.range.first}", name = m.groupValues[1], arguments = argsJson))
        }
        return out
    }

    private fun normalizeArgs(raw: String): String? {
        val quoted = raw.replace(Regex("""<\|?\s*["'`]\s*\|?>"""), "\"")
        val sb = StringBuilder(quoted.length)
        var i = 0
        var inString = false
        while (i < quoted.length) {
            val c = quoted[i]
            if (inString) {
                sb.append(c)
                when {
                    c == '\\' && i + 1 < quoted.length -> { sb.append(quoted[i + 1]); i++ }
                    c == '"' -> inString = false
                }
                i++
                continue
            }
            if (c == '"') { inString = true; sb.append(c); i++; continue }
            if (c == '<') {
                val m = Regex("""^</?\|?[A-Za-z_][A-Za-z0-9_ ]*\|?>""").find(quoted.substring(i))
                if (m != null) { i += m.value.length; continue }
            }
            sb.append(c); i++
        }
        val keysQuoted = quoteBareKeys(sb.toString())
        return if (isValidJsonObject(keysQuoted)) keysQuoted else null
    }

    private fun quoteBareKeys(s: String): String {
        val sb = StringBuilder(s.length + 16)
        var i = 0
        var inString = false
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                sb.append(c)
                when {
                    c == '\\' && i + 1 < s.length -> { sb.append(s[i + 1]); i++ }
                    c == '"' -> inString = false
                }
                i++
                continue
            }
            if (c == '"') { inString = true; sb.append(c); i++; continue }
            if (c == '{' || c == ',') {
                val m = Regex("""^([{,]\s*)([A-Za-z_]\w*)(\s*:)""").find(s.substring(i))
                if (m != null) {
                    sb.append(m.groupValues[1]).append('"').append(m.groupValues[2]).append('"')
                        .append(m.groupValues[3])
                    i += m.value.length
                    continue
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    private fun isValidJsonObject(s: String): Boolean = try {
        json.parseToJsonElement(s).jsonObject; true
    } catch (_: Exception) { false }

    private fun findMatchingBrace(text: String, start: Int): Int? {
        val open = text.indexOf('{', start)
        if (open < 0) return null
        var depth = 0
        var i = open
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\') i++
                else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return null
    }

    private fun parseJsonFunctionCall(jsonStr: String, position: Int): FunctionCall? {
        return try {
            val obj = json.parseToJsonElement(jsonStr).jsonObject
            val name = obj["function"]?.jsonPrimitive?.content ?: return null
            val args = obj["args"]?.jsonObject?.toString() ?: "{}"
            FunctionCall(
                id = "fc_${position}",
                name = name,
                arguments = args,
            )
        } catch (_: Exception) { null }
    }
}
