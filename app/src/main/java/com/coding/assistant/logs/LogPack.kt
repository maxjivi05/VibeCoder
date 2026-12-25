package com.coding.assistant.logs

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
data class LogSign(val id: String, val pattern: String, val layer: String, val meaning: String, val fix: String, val severity: String, val clearedBy: String = "", val search: String = "") {
    val rank: Int get() = listOf("fatal", "problem", "info").indexOf(severity).takeIf { it >= 0 } ?: 2
}

@Serializable
data class LogMilestone(val pattern: String, val label: String)

@Serializable
data class LogTopic(val pattern: String, val words: List<String>)

@Serializable
data class LogLaunches(val start: String, val end: String, val step: String, val runner: String, val window: String, val ignored: List<String>) {
    val startRule by lazy { LineRule(start) }
    val endRule by lazy { LineRule(end) }
    val stepRule by lazy { LineRule(step) }
    val runnerRule by lazy { LineRule(runner) }
    val windowRule by lazy { LineRule(window) }
}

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
    val repository: String = "",
    val version: String = "",
    val sessionFile: String = "",
    val started: String = "",
    val closing: String = "",
    val launches: LogLaunches? = null,
    val topics: List<LogTopic> = emptyList(),
    val archive: String = "",
) {
    private val fileRules by lazy { files.map { it.toRegex(RegexOption.IGNORE_CASE) } }
    private val contentRules by lazy { content.map(::LineRule) }
    val milestoneRules by lazy { milestones.map { it to LineRule(it.pattern) } }
    val endingRules by lazy { endings.map { it to LineRule(it.pattern) } }
    val signRules by lazy { signs.map { it to LineRule(it.pattern) } }
    val clearRules by lazy { signs.filter { it.clearedBy.isNotEmpty() }.map { it to LineRule(it.clearedBy) } }
    val closingRule by lazy { closing.takeIf { it.isNotEmpty() }?.let(::LineRule) }
    private val startedRule by lazy { started.toRegex() }
    private val versionRule by lazy { version.toRegex(RegexOption.MULTILINE) }
    private val harmlessRules by lazy { harmless.map(::LineRule) }
    private val detailRules by lazy { detailLines.map(::LineRule) }
    private val mainRules by lazy { mainFiles.map { it.toRegex(RegexOption.IGNORE_CASE) } }
    private val mentionRule by lazy { mention.toRegex(RegexOption.IGNORE_CASE) }

    fun ownsFile(name: String): Boolean = fileRules.any { it.containsMatchIn(name) }

    fun ownsLine(line: String): Boolean = contentRules.any { it.matches(line, line.lowercase()) }

    fun isHarmless(line: String, small: String): Boolean = harmlessRules.any { it.matches(line, small) }

    fun isDetail(line: String): Boolean = detailRules.any { it.matches(line, line.lowercase()) }

    fun placeOf(file: String): Int = mainRules.indexOfFirst { it.containsMatchIn(file) }.let { if (it < 0) mainRules.size else it }

    private val topicRules by lazy { topics.map { it to it.pattern.toRegex(RegexOption.IGNORE_CASE) } }

    fun wordsFor(problem: String): List<String> =
        topicRules.mapNotNull { (topic, rule) -> rule.find(problem)?.let { it.range.first to topic.words } }.sortedBy { it.first }.take(2).flatMap { (_, words) -> words.take(3) }.distinct()

    fun versionIn(text: String): String? = if (version.isEmpty()) null else versionRule.find(text)?.groupValues?.get(1)

    fun startOf(lines: List<String>): String? {
        if (started.isEmpty()) return null
        val (month, day, time, year) = lines.firstNotNullOfOrNull { startedRule.find(it) }?.destructured ?: return null
        val index = MONTHS.indexOf(month.lowercase()).takeIf { it >= 0 } ?: return null
        return "$year-${"%02d".format(Locale.ROOT, index + 1)}-${day.padStart(2, '0')} $time"
    }

    fun isMentioned(text: String): Boolean = mentionRule.containsMatchIn(text)

    companion object {
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): LogPack = json.decodeFromString(serializer(), text)
    }
}

class LineRule(pattern: String) {
    private val regex = pattern.toRegex(RegexOption.IGNORE_CASE)
    private val anchor = anchorOf(pattern).lowercase()

    fun find(line: String, small: String): MatchResult? = if (anchor.isEmpty() || small.contains(anchor)) regex.find(line) else null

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
