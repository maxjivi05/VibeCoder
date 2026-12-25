package com.coding.assistant.logs

import com.coding.assistant.agent.Aside
import com.coding.assistant.agent.Research

class LogResearch(private val aside: Aside, private val reports: KnownReports, private val onSearch: (String) -> Unit = {}) {
    suspend fun look(pack: LogPack, request: String, review: String = request): String? {
        if (pack.repository.isBlank()) return null
        val problem = LogReader.complaintIn(request)
        val lines = Research.parseQueries(aside.ask("$ASK ${pack.name} $WRITE", START, TOKENS)).map { it.replace(pack.name, "", ignoreCase = true).trim() }
        val keywords = lines.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() && it.count(Char::isWhitespace) < 3 }.take(KEYWORDS)
        val named = lines.firstOrNull()?.substringBefore(',')?.trim()?.takeIf { it.length > 3 && it.lowercase() in problem.lowercase() && !it.contains("steam", ignoreCase = true) }
        val game = named ?: LogReader.lastGameIn(review)
        val said = pack.signRules.filter { (_, rule) -> problem.lines().any { rule.matches(it, it.lowercase()) } }.map { it.first }
        val signs = pack.signs.filter { it.search.isNotEmpty() && (it in said || it.meaning in review) }.sortedBy { if (it in said) -1 else it.rank }.take(SIGNS).map { it.search }
        if (keywords.isEmpty() && signs.isEmpty() && game == null) return null
        onSearch((listOfNotNull(game) + signs + keywords).distinct().joinToString(", "))
        val known = said.joinToString("") { "[The user's own words name a known problem. ${it.meaning} Fix: ${it.fix}]\n" }
        val found = reports.look(pack, KnownReports.Topic(game, signs, keywords, problem, pack.versionIn(review)))
        return (known + found.orEmpty()).ifEmpty { null }
    }

    private companion object {
        const val KEYWORDS = 7
        const val SIGNS = 2
        const val TOKENS = 70
        const val START = "Keywords:\n"
        const val ASK = "Before you go on, choose keywords to find the user's problem in the bug reports of"
        const val WRITE =
            "(the program itself is not a keyword). Do not call a tool and do not answer the request now. Reply only with 6 lines, one keyword on each, one word or a fixed two-word term: " +
                "first the game or program that fails, then the feature that goes wrong as a developer calls it, then the most unusual word of the error, then other words for the same fault. " +
                "Only what the user complains about, not every error of the log. No phone, chip or version, and no general words such as crash, error, launch or game."
    }
}
