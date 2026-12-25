package com.coding.assistant.logs

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class LogSign(val id: String, val pattern: String, val layer: String, val meaning: String, val fix: String, val severity: String) {
    val rank: Int get() = listOf("fatal", "problem", "info").indexOf(severity).takeIf { it >= 0 } ?: 2
}

@Serializable
data class LogMilestone(val pattern: String, val label: String)

@Serializable
data class LogPack(
    val name: String,
    val mention: String,
    val skills: List<String>,
    val files: List<String>,
    val content: List<String>,
    val details: List<String>,
    val detailLines: List<String>,
    val mainFiles: List<String>,
    val harmless: List<String>,
    val milestones: List<LogMilestone>,
    val signs: List<LogSign>,
    val endings: List<LogMilestone>,
    val openEnding: String,
) {
    private val fileRules by lazy { files.map { it.toRegex(RegexOption.IGNORE_CASE) } }
    private val contentRules by lazy { content.map(::LineRule) }
    val milestoneRules by lazy { milestones.map { it to LineRule(it.pattern) } }
    val endingRules by lazy { endings.map { it to LineRule(it.pattern) } }
    val signRules by lazy { signs.map { it to LineRule(it.pattern) } }
    private val harmlessRules by lazy { harmless.map(::LineRule) }
    private val detailRules by lazy { detailLines.map(::LineRule) }
    private val mainRules by lazy { mainFiles.map { it.toRegex(RegexOption.IGNORE_CASE) } }
    private val mentionRule by lazy { mention.toRegex(RegexOption.IGNORE_CASE) }

    fun ownsFile(name: String): Boolean = fileRules.any { it.containsMatchIn(name) }

    fun ownsLine(line: String): Boolean = contentRules.any { it.matches(line, line.lowercase()) }

    fun isHarmless(line: String, small: String): Boolean = harmlessRules.any { it.matches(line, small) }

    fun isDetail(line: String): Boolean = detailRules.any { it.matches(line, line.lowercase()) }

    fun placeOf(file: String): Int = mainRules.indexOfFirst { it.containsMatchIn(file) }.let { if (it < 0) mainRules.size else it }

    fun isMentioned(text: String): Boolean = mentionRule.containsMatchIn(text)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): LogPack = json.decodeFromString(serializer(), text)
    }
}

class LineRule(pattern: String) {
    private val regex = pattern.toRegex(RegexOption.IGNORE_CASE)
    private val anchor = anchorOf(pattern).lowercase()

    fun matches(line: String, small: String): Boolean = (anchor.isEmpty() || small.contains(anchor)) && regex.containsMatchIn(line)

    companion object {
        private const val SHORTEST = 4

        fun anchorOf(pattern: String): String {
            var best = ""
            val run = StringBuilder()
            var depth = 0
            var i = 0
            fun close() {
                if (run.length > best.length) best = run.toString()
                run.clear()
            }
            while (i < pattern.length) {
                val c = pattern[i]
                when {
                    c == '|' && depth == 0 -> return ""
                    c == '\\' && i + 1 < pattern.length -> {
                        val next = pattern[++i]
                        if (depth == 0 && !next.isLetterOrDigit()) run.append(next) else close()
                    }
                    c == '[' -> {
                        close()
                        i++
                        while (i < pattern.length && pattern[i] != ']') i += if (pattern[i] == '\\') 2 else 1
                    }
                    c == '(' -> { close(); depth++ }
                    c == ')' -> { close(); depth-- }
                    c == '?' || c == '*' || c == '{' -> {
                        if (run.isNotEmpty()) run.setLength(run.length - 1)
                        close()
                        if (c == '{') i = pattern.indexOf('}', i).coerceAtLeast(i)
                    }
                    c in "+.^$" -> close()
                    depth == 0 -> run.append(c)
                }
                i++
            }
            close()
            return best.takeIf { it.length >= SHORTEST }.orEmpty()
        }
    }
}
