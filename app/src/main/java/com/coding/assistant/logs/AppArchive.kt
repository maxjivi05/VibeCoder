package com.coding.assistant.logs

import com.coding.assistant.net.Web
import kotlinx.serialization.Serializable

@Serializable
data class AppSetting(val name: String, val where: String, val words: String = "", val about: String = "")

@Serializable
data class AppGuide(val title: String, val file: String, val text: String)

@Serializable
data class AppArchive(
    val built: String,
    val releases: List<AppRelease> = emptyList(),
    val settings: List<AppSetting> = emptyList(),
    val guides: List<AppGuide> = emptyList(),
    val reports: List<KnownReport> = emptyList(),
) {
    fun settingsFor(problem: String): List<AppSetting> {
        val asked = KnownReports.wordsOf(problem)
        return settings.map { setting ->
            val name = KnownReports.wordsOf(setting.name)
            val also = KnownReports.wordsOf(setting.words)
            val about = KnownReports.wordsOf(setting.about)
            setting to asked.sumOf { (if (it in name) 3 else 0) + (if (it in also) 2 else 0) + (if (it in about) 1 else 0) }
        }.filter { it.second >= FEWEST }.sortedByDescending { it.second }.take(MOST_SETTINGS).map { it.first }
    }

    fun guidesFor(problem: String): List<AppGuide> {
        val asked = KnownReports.wordsOf(problem)
        val fitting = guides.filter { guide -> asked.count { it in KnownReports.wordsOf("${guide.title} ${guide.text}") } >= 2 }
        val byTitle = fitting.associateBy { "${it.title} ${it.file}" }
        return KnownReports.rank(byTitle.map { (title, guide) -> KnownReport(0, title, body = guide.text) }, problem).take(MOST_GUIDES).mapNotNull { byTitle[it.title] }
    }

    fun facts(pack: LogPack, problem: String, room: Int): String = buildString {
        val wanted = "$problem ${pack.wordsFor(problem).joinToString(" ")}"
        appendLine("[$HEADER ${pack.name} as of $built. Only these settings exist. Write names and places exactly like this, and never invent one.]")
        if (room > LIST_ROOM) settings.groupBy { it.where }.forEach { (where, all) -> appendLine("$where: ${all.joinToString { it.name }}") }
        val near = settingsFor(wanted)
        if (near.isNotEmpty()) {
            appendLine("Closest to this request, use one only if it fits:")
            near.forEach { appendLine("- ${it.name} (${it.where})${if (it.about.isEmpty()) "" else ": ${it.about}"}") }
        }
        val how = guidesFor(wanted)
        if (how.isNotEmpty()) {
            appendLine("How it works, from the developers' notes in ${pack.repository}:")
            how.forEach { appendLine("- ${it.title} (${it.file}): ${it.text}") }
        }
    }.trim()

    companion object {
        const val HEADER = "SETTINGS AND SCREENS OF"
        private const val FEWEST = 3
        private const val MOST_SETTINGS = 6
        private const val MOST_GUIDES = 2
        private const val LIST_ROOM = 24_000

        fun parse(text: String): AppArchive = Web.json.decodeFromString<AppArchive>(text)
    }
}
