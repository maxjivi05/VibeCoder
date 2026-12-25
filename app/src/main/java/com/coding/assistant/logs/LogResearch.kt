package com.coding.assistant.logs

import com.coding.assistant.agent.Aside
import com.coding.assistant.agent.Research

class LogResearch(private val aside: Aside, private val reports: KnownReports, private val onSearch: (String) -> Unit = {}) {
    class Answer(val text: String, val searchWeb: Boolean)

    fun facts(pack: LogPack, request: String): String? = reports.archive(pack)?.let { factsOf(it, pack, LogReader.complaintIn(request)) }

    private fun factsOf(archive: AppArchive, pack: LogPack, problem: String): String =
        archive.facts(pack, problem, if (aside.inChat("[${AppArchive.HEADER} ${pack.name}")) 0 else aside.roomInChars(RESERVE))

    suspend fun look(pack: LogPack, request: String, review: String = request, earlier: String = ""): Answer? {
        if (pack.repository.isBlank()) return null
        val hasLog = LogReader.TITLE in review
        val complaint = LogReader.complaintIn(request)
        val problem = if (complaint.length >= SHORT || earlier.isBlank()) complaint else "${LogReader.complaintIn(earlier)}\n$complaint"
        val lines = Research.parseQueries(aside.ask("$ASK ${pack.name} $WRITE", START, TOKENS)).map { it.replace(pack.name, "", ignoreCase = true).trim() }
        val keywords = lines.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() && it.count(Char::isWhitespace) < 3 }.take(KEYWORDS)
            .ifEmpty { KnownReports.titleWords(problem).take(KEYWORDS) }
        val named = lines.firstOrNull()?.substringBefore(',')?.trim()?.takeIf { it.length > 3 && it.lowercase() in problem.lowercase() && !it.contains("steam", ignoreCase = true) }
        val game = named ?: LogReader.lastGameIn(review)
        val said = pack.signRules.filter { (_, rule) -> problem.lines().any { rule.matches(it, it.lowercase()) } }.map { it.first }
        val signs = pack.signs.filter { it.search.isNotEmpty() && (it in said || it.meaning in review) }.sortedBy { if (it in said) -1 else it.rank }.take(SIGNS).map { it.search }
        val archive = reports.archive(pack)
        val facts = archive?.let { factsOf(it, pack, problem) }.orEmpty()
        val ask = if (hasLog) "" else NO_LOG
        if (keywords.isEmpty() && signs.isEmpty() && game == null) return listOf(facts, ask).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { null }?.let { Answer(it, false) }
        onSearch((listOfNotNull(game) + signs + keywords).distinct().joinToString(", "))
        val known = said.joinToString("") { "[The user's own words name a known problem. ${it.meaning} Fix: ${it.fix}]\n" }
        val found = reports.look(pack, KnownReports.Topic(game, signs, keywords, problem, pack.versionIn(review), hasLog), archive)
        val text = listOf(facts, known + found?.text.orEmpty(), ask).filter { it.isNotBlank() }.joinToString("\n\n")
        return if (text.isEmpty()) null else Answer(text, found != null && found.online && !found.clear && known.isEmpty())
    }

    private companion object {
        const val KEYWORDS = 7
        const val SIGNS = 2
        const val TOKENS = 70
        const val SHORT = 40
        const val RESERVE = 4_000
        const val NO_LOG =
            "[NO LOG was shared yet. Do not claim a certain cause. Answer in this order: 1. what it most likely is, as a known report with its fix, or as the layer that fails if nothing matches; " +
                "2. at most three safe steps to try now, each easy to undo; 3. ask for the log: make it happen once, then In-game menu › Session › Report a problem, or Settings › Developer › Latest session logs, " +
                "then share the zip to this app; 4. at most two short questions whose answer would change the advice.]"
        const val START = "Keywords:\n"
        const val ASK = "Before you go on, choose keywords to find the user's problem in the bug reports of"
        const val WRITE =
            "(the program itself is not a keyword). Do not call a tool and do not answer the request now. Reply only with 6 lines, one keyword on each, one word or a fixed two-word term: " +
                "first the game or program that fails, then the feature that goes wrong as a developer calls it, then the most unusual word of the error, then other words for the same fault. " +
                "Only what the user complains about, not every error of the log. No phone, chip or version, and no general words such as crash, error, launch or game."
    }
}
