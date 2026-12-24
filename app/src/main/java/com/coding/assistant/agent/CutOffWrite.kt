package com.coding.assistant.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

object CutOffWrite {
    const val TOOL = "write_file"
    const val FLAG = "cutOff"
    private const val MIN_LINES = 5
    private val path = Regex(""""filePath"\s*:\s*("(?:[^"\\]|\\.)*")""")
    private val content = Regex(""""content"\s*:\s*"""")
    private val append = Regex(""""append"\s*:\s*"?true""")
    private val newLine = Regex("""\\n""")
    private val halfEscape = Regex("""\\(?:u[0-9a-fA-F]{0,3})?$""")

    fun repair(args: String): String? {
        val start = content.find(args) ?: return null
        val head = args.substring(0, start.range.first)
        val file = path.find(head)?.groupValues?.get(1)?.let(::decode) ?: return null
        val raw = args.substring(start.range.last + 1)
        if (endOfString(raw)) return null
        val text = decode("\"${withoutHalfEscape(raw).replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")}\"") ?: return null
        val whole = text.substringBeforeLast('\n', "")
        if (whole.count { it == '\n' } + 1 < MIN_LINES) return null
        return buildJsonObject {
            put("filePath", file)
            put("content", whole + "\n")
            if (append.containsMatchIn(head)) put("append", true)
            put(FLAG, true)
        }.toString()
    }

    fun progress(args: String): Pair<String, Int>? {
        val file = path.find(args)?.groupValues?.get(1)?.let(::decode) ?: return null
        val start = content.find(args) ?: return null
        return file.substringAfterLast('/') to newLine.findAll(args, start.range.last).count() + 1
    }

    private fun endOfString(raw: String): Boolean {
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '"') return true
            i += if (raw[i] == '\\') 2 else 1
        }
        return false
    }

    private fun withoutHalfEscape(raw: String): String {
        val tail = halfEscape.find(raw) ?: return raw
        val slashes = raw.substring(0, tail.range.first).takeLastWhile { it == '\\' }.length
        return if (slashes % 2 == 0) raw.substring(0, tail.range.first) else raw
    }

    private fun decode(literal: String): String? =
        runCatching { (Json.parseToJsonElement(literal).jsonPrimitive as JsonPrimitive).content }.getOrNull()
}
