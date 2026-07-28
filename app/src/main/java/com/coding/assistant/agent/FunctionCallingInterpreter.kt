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

    /**
     * Parses model output for function calls in several formats, STRICTEST FIRST:
     *
     * 1. Raw JSON object: {"function": "name", "args": {...}}
     * 2. Gemma native:    <|tool_call|>name({...})
     * 3. XML-style:       <function_call> name({...}) </function_call>
     * 4. OpenAI-style:    {"name": "name", "arguments": "{...}"}
     * 5. Markdown fenced ```json { ... } ```
     * 6. Lenient salvage of a call whose JSON is broken by unescaped quotes in `content`
     * 7. Lenient salvage of invented junk-token syntax
     *
     * The first phase that yields anything wins and the rest are skipped. Running every
     * phase over the same text (as this used to) meant one call could be matched twice —
     * once verbatim and once by a salvage phase that rewrote its arguments — and the
     * dedup-by-argument-string missed the pair, so the tool ran twice, the second time
     * with mangled input.
     */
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
                // Within one format the same call can still legitimately appear twice
                // (e.g. the model echoes itself); collapse exact duplicates only.
                val deduped = calls.distinctBy { it.name + "|" + canonicalArgs(it.arguments) }
                return ParseResult.FunctionCallDetected(deduped)
            }
        }
        return ParseResult.TextOnly(text)
    }

    /**
     * Remove everything from [text] that is part of a tool call, leaving just the model's
     * prose. Used so the stored assistant turn doesn't carry the call payload twice.
     */
    fun stripCallSyntax(text: String): String {
        var s = text
        // Fenced blocks that contain a call, then bare call objects/tags.
        s = s.replace(Regex("""```(?:json)?\s*\{[^`]*?"(?:function|name)"\s*:[^`]*?```""",
            setOf(RegexOption.DOT_MATCHES_ALL)), "")
        s = s.replace(Regex("""<function_call>.*?</function_call>""",
            setOf(RegexOption.DOT_MATCHES_ALL)), "")
        // Balanced JSON call objects, located the same way the parser locates them.
        for (marker in listOf(""""function"\s*:""", """"name"\s*:\s*"[^"]+"\s*,\s*"arguments"""")) {
            while (true) {
                val m = Regex(marker).find(s) ?: break
                val open = s.lastIndexOf('{', m.range.first).takeIf { it >= 0 } ?: break
                val close = findMatchingBrace(s, open) ?: break
                s = s.removeRange(open, close + 1)
            }
        }
        // Any leftover tool-call tag plus its parenthesised args.
        s = s.replace(Regex("""<\|?/?(?:tool_call|tool_code|function_call|tool)[^>]*\|?>""" +
            """\s*(?:call\s*:)?\s*\w*\s*\(?\s*""", RegexOption.DOT_MATCHES_ALL), "")
        return s.trim()
    }

    /** Order-insensitive form of an args object, so `{"a":1,"b":2}` == `{"b":2,"a":1}`. */
    private fun canonicalArgs(args: String): String = try {
        json.parseToJsonElement(args).jsonObject.entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
    } catch (_: Exception) { args.trim() }

    // ========================================================================
    // Format 1: Raw JSON like  {"function":"name","args":{...}}
    // ========================================================================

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

    // ========================================================================
    // Format 5: Markdown fenced code blocks
    // ========================================================================

    private fun findMarkdownBlocks(text: String): List<FunctionCall> {
        val out = mutableListOf<FunctionCall>()
        // Locate the fence, then brace-match the object inside it. The previous regex
        // stopped at the first '}', so any call with a nested "args" object never parsed.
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

    // ========================================================================
    // Format 3: XML-style  <function_call> name({...}) </function_call>
    // ========================================================================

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

    // ========================================================================
    // Format 4: OpenAI-compatible  {"name": "tool", "arguments": "{\"key\":\"val\"}"}
    // ========================================================================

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

    // ========================================================================
    // Format 2: Gemma native  <|tool_call|>name({"key": "val"})
    // ========================================================================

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

    // ========================================================================
    // Format 6: Lenient salvage — valid shape, but a string value broke the JSON
    //   Very common when a small model writes code into write_file's `content`:
    //   unescaped quotes and inline braces make the object unparseable even though
    //   the call itself is correct. Pull the fields out by hand so the file lands.
    // ========================================================================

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
        // Short, well-behaved single-string args: quote-delimited, standard escapes only.
        for (key in listOf("filePath", "query", "command", "findRegex", "replaceString")) {
            Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(slice)
                ?.let { argMap[key] = unescapeJson(it.groupValues[1]) }
        }
        // `content` may contain anything (quotes, braces, newlines): take greedily from the
        // opening quote to the LAST `"}}` (args-close + call-close), falling back to `"}`.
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

    /** Build a valid JSON args object from extracted (already-unescaped) string values. */
    private fun buildArgsJson(m: Map<String, String>): String = buildString {
        append('{')
        m.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) append(',')
            append('"').append(k).append("\":")
            append(kotlinx.serialization.json.JsonPrimitive(v).toString())
        }
        append('}')
    }

    // ========================================================================
    // Format 7: Lenient salvage of invented junk-token syntax
    //   The model sometimes emits its own broken tool-call syntax, e.g.:
    //     <|tool_call>call:run_shell_command{command:<|"|>./build.sh -p<|"|>}<tool_call|>
    //   Malformed tags, a "call:" prefix, no parens, and invented <|"|> quote tokens. We
    //   require a tool-call-ish marker so prose isn't misparsed, then normalize the junk.
    // ========================================================================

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

    /**
     * Turn a model's junk-token arg blob into valid JSON, or null if it can't be salvaged.
     *
     * Rewrites apply ONLY outside quoted string values. The previous version ran its
     * tag-stripping regex over the whole blob, so a `content` holding real HTML had every
     * `<div>`/`</div>` silently deleted before the file was written.
     */
    private fun normalizeArgs(raw: String): String? {
        // Invented quote tokens (<|"|>, <| ' |>) delimit values, so they are resolved first
        // — until they become real quotes there is no reliable notion of "inside a string".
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
            // Outside a string: drop stray <|...|> / <...> junk tokens.
            if (c == '<') {
                val m = Regex("""^</?\|?[A-Za-z_][A-Za-z0-9_ ]*\|?>""").find(quoted.substring(i))
                if (m != null) { i += m.value.length; continue }
            }
            sb.append(c); i++
        }
        // Quote bare keys:  {command: "x"} -> {"command": "x"}  (keys are outside strings).
        val keysQuoted = quoteBareKeys(sb.toString())
        return if (isValidJsonObject(keysQuoted)) keysQuoted else null
    }

    /** Add quotes around unquoted object keys, skipping anything inside a string value. */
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

    // ========================================================================
    // Helpers
    // ========================================================================

    private fun isValidJsonObject(s: String): Boolean = try {
        json.parseToJsonElement(s).jsonObject; true
    } catch (_: Exception) { false }

    /** Index of the '}' closing the '{' at [start], ignoring braces inside strings. */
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
