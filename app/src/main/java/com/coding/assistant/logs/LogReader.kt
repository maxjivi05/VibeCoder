package com.coding.assistant.logs

import java.io.File

data class LogReview(val pack: LogPack?, val text: String)

class LogReader(private val packs: () -> List<LogPack>) {
    private class Hit(val file: String, val line: Int, val text: String, var count: Int = 1, var last: Int = line)

    fun packMentioned(text: String): LogPack? = packs().firstOrNull { it.isMentioned(text) }

    fun skillsFor(request: String): List<String> {
        packs().firstOrNull { "$TITLE ${it.name}" in request }?.let { return it.skills }
        if (TITLE in request) return listOf(GENERAL)
        val pack = packMentioned(request) ?: return emptyList()
        return if (broken.containsMatchIn(request)) pack.skills else pack.skills.take(1)
    }

    fun looksLikeLog(name: String, lines: List<String>): Boolean {
        if (packs().any { it.ownsFile(name) }) return true
        if (name.substringAfterLast('.', "").lowercase() in CODE) return false
        if (packs().any { pack -> lines.any(pack::ownsLine) }) return true
        val shown = lines.filter { it.isNotBlank() }
        if (shown.size < FEWEST) return false
        return shown.count { stamped.containsMatchIn(it) } * 3 >= shown.size
    }

    fun isLog(source: File): Boolean = LogArchive.logs(source).any { file -> looksLikeLog(file.name, file.head(PROBED)) }

    fun reviewPasted(text: String, limit: Int, folder: File): LogReview? {
        if (TITLE in text || !looksLikeLog("", text.lines().take(PROBED))) return null
        val file = File.createTempFile("pasted", ".log", folder)
        return try {
            file.writeText(text)
            review(PASTED, file, limit)
        } finally {
            file.delete()
        }
    }

    fun review(title: String, source: File, limit: Int): LogReview {
        val files = LogArchive.logs(source)
        val pack = packs().firstOrNull { pack -> pack.ownsFile(title) || files.any { file -> pack.ownsFile(file.name) || file.head(PROBED).any(pack::ownsLine) } }
        val signs = LinkedHashMap<LogSign, Hit>()
        val reached = HashMap<LogMilestone, Hit>()
        val others = LinkedHashMap<String, Hit>()
        val endings = ArrayList<Pair<String, List<String>>>()
        val ends = HashMap<LogMilestone, Hit>()
        val counts = LinkedHashMap<String, Int>()
        var details: List<String> = emptyList()
        val repeated = files.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        for (file in files) {
            val name = if (!source.isDirectory) title else if (file.name in repeated) file.relativeTo(source).path else file.name
            val tail = ArrayDeque<String>()
            var number = 0
            file.useText { raw ->
                number++
                val line = raw.take(LONGEST).replace(colour, "").trimEnd()
                if (line.isBlank()) return@useText
                tail += line
                if (tail.size > TAIL) tail.removeFirst()
                val small = line.lowercase()
                var known = false
                pack?.signRules?.forEach { (sign, rule) ->
                    if (rule.matches(line, small)) {
                        known = true
                        signs.getOrPut(sign) { Hit(name, number, line, 0) }.apply { count++; last = number }
                    }
                }
                pack?.milestoneRules?.forEach { (stone, rule) -> if (stone !in reached && rule.matches(line, small)) reached[stone] = Hit(name, number, line) }
                pack?.endingRules?.forEach { (end, rule) -> if (end !in ends && rule.matches(line, small)) ends[end] = Hit(name, number, line) }
                if (!known && SIGNS_OF_TROUBLE.any { it in small } && trouble.containsMatchIn(line) && pack?.isHarmless(line, small) != true) {
                    val key = line.replace(stamp, "").replace(digits, "#").take(KEY)
                    val hit = others[key]
                    if (hit != null) { hit.count++; hit.last = number } else if (others.size < MOST_KINDS) others[key] = Hit(name, number, line)
                }
            }
            counts[name] = number
            if (pack != null && details.isEmpty() && pack.details.any { file.name.contains(it, ignoreCase = true) }) details = file.head(DETAILS).filter(pack::isDetail)
            if (tail.isNotEmpty()) endings += name to tail.toList()
        }
        return LogReview(pack, render(title, pack, counts, details, verdict(pack, signs, ends), reached, signs, others.values, endings, limit))
    }

    private fun render(
        title: String, pack: LogPack?, counts: Map<String, Int>, details: List<String>, verdict: String?, reached: Map<LogMilestone, Hit>,
        signs: Map<LogSign, Hit>, others: Collection<Hit>, endings: List<Pair<String, List<String>>>, limit: Int,
    ): String {
        val sections = ArrayList<Pair<Int, String>>()
        sections += 100 to "$TITLE ${pack?.name ?: "general"}: $title. The app scanned every line of it; ${counts.size} files, ${counts.values.sum()} lines."
        if (verdict != null) sections += 100 to verdict
        if (pack != null) {
            val found = signs.entries.sortedWith(compareBy({ it.key.rank }, { it.value.count }))
            val listed = found.map { (sign, hit) ->
                "- [${sign.severity}, ${sign.layer}] ${place(hit)}: ${hit.text.trim().take(QUOTED)}\n  means: ${sign.meaning}\n  fix: ${sign.fix}"
            }
            sections += 35 to "KNOWN PROBLEMS FOUND" + if (listed.isEmpty()) ": none of the ${pack.signs.size} known ones" else listed.joinToString("\n", "\n")
            if (reached.isNotEmpty()) {
                val stones = pack.milestones.filter { it in reached }.joinToString("\n") { "- ${it.label} (${place(reached.getValue(it))})" }
                sections += 12 to "START-UP STEPS REACHED\n$stones"
            }
        }
        if (details.isNotEmpty()) sections += 16 to "DEVICE AND SETTINGS\n${details.joinToString("\n") { it.take(QUOTED) }}"
        val worst = others.sortedWith(compareByDescending<Hit> { grave.containsMatchIn(it.text) }.thenBy { pack?.placeOf(it.file) ?: 0 }.thenBy { it.count }).take(OTHERS)
        if (worst.isNotEmpty()) {
            sections += 17 to "OTHER LINES THAT LOOK LIKE TROUBLE (many can be harmless)\n" + worst.joinToString("\n") { "- ${place(it)}: ${it.text.trim().take(QUOTED)}" }
        }
        val ends = endings.sortedWith(compareBy<Pair<String, List<String>>> { pack?.placeOf(it.first) ?: 0 }.thenByDescending { counts[it.first] ?: 0 }).take(ENDINGS)
        if (ends.isNotEmpty()) sections += 20 to ends.joinToString("\n") { (name, lines) -> "LAST LINES OF $name\n${lines.joinToString("\n") { it.take(QUOTED) }}" }
        sections += 100 to "To see more, read the file at these line numbers or search it. Base every claim on a line of the log and say what is only a guess."
        val fixed = sections.filter { it.first == 100 }.sumOf { it.second.length + 2 }
        val room = (limit - fixed).coerceAtLeast(500)
        val parts = sections.filter { it.first < 100 }
        val spare = parts.sumOf { (share, text) -> (room * share / 100 - text.length).coerceAtLeast(0) }
        val short = parts.count { (share, text) -> text.length > room * share / 100 }.coerceAtLeast(1)
        return sections.joinToString("\n\n") { (share, text) -> if (share == 100) text else fit(text, room * share / 100 + spare / short) }
    }

    private fun verdict(pack: LogPack?, signs: Map<LogSign, Hit>, ends: Map<LogMilestone, Hit>): String? {
        if (pack == null) return null
        val worst = signs.entries.filter { it.key.rank < 2 }.sortedWith(compareBy({ it.key.rank }, { it.value.count }))
            .let { found -> found.filter { it.key.rank == found.first().key.rank } }.take(CAUSES)
        val cause = if (worst.isEmpty()) {
            "No known problem is in this log. Unless the user describes a fault, say that the log looks healthy and ask what they saw. " +
                "Do not present one of the other lines as the cause without a clear reason."
        } else {
            "What went wrong: " + worst.joinToString(" ") { (sign, hit) -> "${sign.meaning} (${place(hit)})" } +
                " This is real, not a false alarm" + if (worst.size > 1) "; these may share one cause, and the earliest matters most." else "."
        }
        val ending = pack.endings.firstOrNull { it in ends }?.let { "${it.label} (${place(ends.getValue(it))})" } ?: pack.openEnding
        return "VERDICT OF THE SCAN (start your answer from this)\n- $cause\n- How the session ended: $ending"
    }

    private fun fit(text: String, room: Int): String {
        if (text.length <= room) return text
        val cut = text.take(room).substringBeforeLast('\n')
        return "$cut\n(more was found, left out here)"
    }

    private fun place(hit: Hit) = "${hit.file}:${hit.line}" + if (hit.count > 1) ", ${hit.count} times, last at ${hit.last}" else ""

    private fun File.head(count: Int): List<String> = runCatching {
        bufferedReader().use { reader -> generateSequence { reader.readLine() }.take(count).map { it.take(LONGEST) }.toList() }
    }.getOrDefault(emptyList())

    private fun File.useText(each: (String) -> Unit) = bufferedReader().use { reader ->
        var left = MOST_LINES
        while (left-- > 0) each(reader.readLine() ?: break)
    }

    companion object {
        const val TITLE = "LOG REVIEW"
        const val GENERAL = "log-review"
        private const val PASTED = "the pasted log"
        private const val PROBED = 200
        private const val FEWEST = 5
        private const val LONGEST = 2_000
        private const val MOST_LINES = 1_500_000
        private const val MOST_KINDS = 4_000
        private const val TAIL = 12
        private const val DETAILS = 400
        private const val KEY = 160
        private const val QUOTED = 220
        private const val OTHERS = 25
        private const val ENDINGS = 2
        private const val CAUSES = 3
        private val CODE = setOf("kt", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "c", "cpp", "h", "rs", "go", "sh", "json", "xml", "yml", "yaml", "md", "csv", "gradle", "kts", "toml", "sql")
        private const val WHEN = """(?:\d{4}-\d\d-\d\d|\d\d-\d\d|\d\d/\d\d)[ T]\d\d:\d\d(?::\d\d)?(?:[.,]\d+)?|\d\d:\d\d:\d\d(?:[.,]\d+)?|\d+\.\d{3,}"""
        private val stamped = Regex("""^\W{0,3}(?:$WHEN)|^(?:[VDIWEF]/|\[?(?:debug|info|warn(?:ing)?|error|trace|fatal)\b)|^(?:[0-9a-f]{4}:)?(?:err|fixme|warn|info|trace):\w""", RegexOption.IGNORE_CASE)
        private val SIGNS_OF_TROUBLE = listOf(
            "fatal", "panic", "exception", "abort", "seg", "sig", "crash", "err", "fail", "denied", "killed", "memory", "can", "unable", "found", "timed", "unsupported", "lost",
        )
        private val stamp = Regex("""^\W{0,3}(?:$WHEN)\s*""")
        private val colour = Regex("\u001B\\[[0-9;]*[A-Za-z]")
        private val broken = Regex(
            """\b(?:logs?|crash\w*|errors?|issues?|problems?|fail\w*|bugs?|black screen|freez\w*|frozen|stuck|slow|lag\w*|fps|stutter\w*|won't|wont|doesn't|doesnt|not work\w*|can't|cant|fix|troubleshoot\w*|why)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val digits = Regex("0x[0-9a-fA-F]+|\\d+")
        private val trouble = Regex(
            """\b(?:fatal|panic|exception|abort(?:ed|ing)?|segfault|segmentation fault|SIG(?:SEGV|ABRT|ILL|KILL|BUS|SYS)|crash(?:ed)?|errors?|err|fail(?:ed|ure)?|denied|killed|""" +
                """out of memory|cannot|can't|unable|not found|timed out|unsupported|lost)\b""", RegexOption.IGNORE_CASE,
        )
        private val grave = Regex("""\b(?:fatal|panic|SIG(?:SEGV|ABRT|ILL|KILL|BUS|SYS)|segmentation fault|aborted|crash(?:ed)?|killed|out of memory|device.lost|unhandled exception)\b""", RegexOption.IGNORE_CASE)
    }
}
