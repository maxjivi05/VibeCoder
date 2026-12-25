package com.coding.assistant.logs

import com.coding.assistant.skills.SkillSet
import java.io.File
import java.time.Duration
import java.time.LocalDateTime

data class LogReview(val pack: LogPack?, val text: String)

class LogReader(private val packs: () -> List<LogPack>) {
    private class Hit(val file: String, val line: Int, val text: String, var count: Int = 1, var last: Int = line)

    private class Launch(val app: String, val name: String, val began: String, val at: String, var open: Int = 1, var ended: String? = null)

    private class Launches(private val rules: LogLaunches) {
        val runs = ArrayList<Launch>()
        private val runners = HashMap<String, String>()
        private val windows = HashSet<String>()
        private val steps = LinkedHashMap<String, String>()

        fun read(line: String, small: String, at: String) {
            rules.windowRule.find(line, small)?.let { windows += it.groupValues[1] }
            rules.runnerRule.find(line, small)?.let { runners[it.groupValues[2]] = it.groupValues[1] }
            rules.stepRule.find(line, small)?.let { steps[it.groupValues[1]] = it.groupValues[2].trim() }
            rules.startRule.find(line, small)?.let { found ->
                val (app, command) = found.destructured
                val running = runs.lastOrNull { it.app == app && it.open > 0 }
                if (running != null) running.open++ else runs += Launch(app, nameOf(command), line.time(), at)
            }
            rules.endRule.find(line, small)?.let { found ->
                val run = runs.lastOrNull { it.app == found.groupValues[1] } ?: return@let
                run.open--
                run.ended = line.time()
            }
        }

        fun render(): List<String> {
            val shown = runs.filter { it.app !in rules.ignored }.takeLast(MOST_RUNS).map { run ->
                val lasted = run.ended?.takeIf { run.open <= 0 }?.let { seconds(run.began, it) }
                val runner = runners[run.app]?.let { " with $it" }.orEmpty()
                val window = if (run.app in windows) "its window came to the front" else "its window never came to the front"
                val end = if (lasted == null) "it was still running when the log ends" else "it ran $lasted seconds, then ended"
                "- ${run.name} (${run.app})$runner: $end; $window (${run.at})"
            }
            val stuck = steps.filter { (app, step) -> app !in rules.ignored && runs.none { it.app == app } && step.isNotEmpty() }
                .map { (app, step) -> "- App $app: no game process was started; the last launch step was: ${step.take(90)}" }
            return shown + stuck.takeLast(MOST_RUNS)
        }

        private fun String.time() = if (startsWith('[')) drop(1).take(TIME) else ""

        private fun seconds(from: String, to: String): Long? =
            runCatching { Duration.between(LocalDateTime.parse(from.replace(' ', 'T')), LocalDateTime.parse(to.replace(' ', 'T'))).seconds }.getOrNull()

        private fun nameOf(command: String): String =
            folder.find(command)?.groupValues?.get(1) ?: program.findAll(command).lastOrNull()?.groupValues?.get(1) ?: UNNAMED

        private companion object {
            const val MOST_RUNS = 5
            const val UNNAMED = "A program"
            val folder = Regex("""steamapps/common/((?!Proton|SteamLinuxRuntime|Steam Linux)[^/"']+)/""")
            val program = Regex("""([^/\\"']+\.(?:exe|sh|x86_64|AppImage|bat))\b""", RegexOption.IGNORE_CASE)
        }
    }

    private fun session(pack: LogPack?, files: List<File>): Triple<List<File>, String?, String?> {
        if (pack == null || pack.sessionFile.isEmpty()) return Triple(files, null, null)
        val main = files.filter { it.name == pack.sessionFile }.map { it to pack.startOf(it.head(HEADER_LINES)) }
        val newest = main.maxByOrNull { it.second.orEmpty() } ?: return Triple(files, null, null)
        val others = main.map { it.first.parentFile }.filter { it != newest.first.parentFile && !newest.first.path.startsWith("${it?.path}/") }
        if (others.isEmpty()) return Triple(files, newest.second, null)
        val kept = files.filterNot { file -> others.any { file.path.startsWith("${it?.path}/") } }
        return Triple(kept, newest.second, "The zip has ${main.size} sessions. This review covers the newest, ${newest.first.parentFile?.name}. To check another, review its folder: ${others.take(4).joinToString { it?.name.orEmpty() }}.")
    }

    fun packIn(text: String): LogPack? = packs().firstOrNull { "$TITLE ${it.name}" in text }

    fun packFor(request: String): LogPack? = packIn(request) ?: packMentioned(request)?.takeIf { TITLE !in request && broken.containsMatchIn(request) }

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

    fun belongsTo(set: SkillSet, title: String, source: File): Boolean = set.ownsLog(title, emptyList()) || LogArchive.logs(source).any { set.ownsLog(it.name, it.head(PROBED)) }

    fun isPasted(set: SkillSet, text: String): Boolean = set.ownsLog("", text.lines().take(PROBED))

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
        val every = LogArchive.logs(source)
        val pack = packs().firstOrNull { pack -> pack.ownsFile(title) || every.any { file -> pack.ownsFile(file.name) || file.head(PROBED).any(pack::ownsLine) } }
        val (files, began, note) = session(pack, every)
        val launches = pack?.launches?.let { Launches(it) }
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
            var old = false
            var closing = false
            file.useText { raw ->
                number++
                if (began != null && raw.length > TIME && raw[0] == '[' && raw[1] == '2' && raw[5] == '-') old = raw.substring(1, TIME + 1) < began
                if (old) return@useText
                val line = raw.take(LONGEST).replace(colour, "").trimEnd()
                if (line.isBlank()) return@useText
                tail += line
                if (tail.size > TAIL) tail.removeFirst()
                val small = line.lowercase()
                var known = false
                launches?.read(line, small, "$name:$number")
                if (!closing && pack?.closingRule?.matches(line, small) == true) closing = true
                pack?.clearRules?.forEach { (sign, rule) -> if (sign in signs && rule.matches(line, small)) signs.remove(sign) }
                pack?.signRules?.forEach { (sign, rule) ->
                    if (rule.matches(line, small)) {
                        known = true
                        if (!closing) signs.getOrPut(sign) { Hit(name, number, line, 0) }.apply { count++; last = number }
                    }
                }
                pack?.milestoneRules?.forEach { (stone, rule) -> if (stone !in reached && rule.matches(line, small)) reached[stone] = Hit(name, number, line) }
                pack?.endingRules?.forEach { (end, rule) -> if (end !in ends && rule.matches(line, small)) ends[end] = Hit(name, number, line) }
                if (!known && !closing && SIGNS_OF_TROUBLE.any { it in small } && trouble.containsMatchIn(line) && pack?.isHarmless(line, small) != true) {
                    val key = line.replace(stamp, "").replace(digits, "#").take(KEY)
                    val hit = others[key]
                    if (hit != null) { hit.count++; hit.last = number } else if (others.size < MOST_KINDS) others[key] = Hit(name, number, line)
                }
            }
            counts[name] = number
            if (pack != null && details.isEmpty() && pack.details.any { file.name.contains(it, ignoreCase = true) }) details = file.head(DETAILS).filter(pack::isDetail)
            if (tail.isNotEmpty()) endings += name to tail.toList()
        }
        return LogReview(pack, render(title, pack, counts, details, verdict(pack, signs, ends), launches?.render().orEmpty(), note, folderOf(source, files, pack), reached, signs, others.values, endings, limit))
    }

    private fun render(
        title: String, pack: LogPack?, counts: Map<String, Int>, details: List<String>, verdict: String?, launches: List<String>, note: String?, folder: String, reached: Map<LogMilestone, Hit>,
        signs: Map<LogSign, Hit>, others: Collection<Hit>, endings: List<Pair<String, List<String>>>, limit: Int,
    ): String {
        val sections = ArrayList<Pair<Int, String>>()
        sections += 100 to "$TITLE ${pack?.name ?: "general"}: $title. The app scanned every line of it; ${counts.size} files, ${counts.values.sum()} lines.$folder" + note?.let { " $it" }.orEmpty()
        if (verdict != null) sections += 100 to verdict
        if (launches.isNotEmpty()) sections += 100 to "$STARTS\n${launches.joinToString("\n")}"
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
        val found = signs.entries.sortedWith(compareBy({ it.key.rank }, { it.value.count }))
        fun list(rank: Int, most: Int) = found.filter { it.key.rank == rank }.take(most).joinToString(" ") { (sign, hit) -> "${sign.meaning} (${place(hit)})" }
        val fatal = list(0, CAUSES)
        val lesser = list(1, CAUSES)
        val cause = when {
            fatal.isNotEmpty() -> "Serious, stopped something: $fatal" + if (lesser.isEmpty()) "" else "\n- Also found, often a side issue: $lesser"
            lesser.isNotEmpty() -> "Nothing fatal. Found, can be a side issue: $lesser"
            else -> "None of the known problems is in this log."
        } + "\n- $WEIGH"
        val ending = pack.endings.firstOrNull { it in ends }?.let { "${it.label} (${place(ends.getValue(it))})" } ?: pack.openEnding
        return "VERDICT OF THE SCAN\n- $cause\n- How the session ended: $ending"
    }

    private fun folderOf(source: File, files: List<File>, pack: LogPack?): String {
        val main = files.firstOrNull { it.name == pack?.sessionFile }?.parentFile ?: return ""
        return if (main == source || !source.isDirectory) "" else " Its files are in ${main.relativeTo(source).path}/."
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
        private const val STARTS = "GAME STARTS IN THIS SESSION"
        private const val MOST_SAID = 1_500
        private val attached = Regex("""(?m)^Attached file .*$|^```.*$""")
        private val started = Regex("""(?m)^- (.+?)(?:\.exe|\.sh)? \(\d+\)""", RegexOption.IGNORE_CASE)

        fun complaintIn(request: String): String = request.substringBefore(TITLE).replace(attached, "").trim().take(MOST_SAID)

        fun lastGameIn(review: String): String? = review.substringAfter(STARTS, "").substringBefore("\n\n").let { started.findAll(it).lastOrNull()?.groupValues?.get(1) }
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
        private const val TIME = 19
        private const val HEADER_LINES = 60
        private const val WEIGH =
            "Compare this with what the user says went wrong. A problem here is the cause only if it explains that. If nothing explains it, say that the log does not show the cause. " +
                "If the user names no fault and nothing serious was found, say that the log looks healthy."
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
