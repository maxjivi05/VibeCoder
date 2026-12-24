package com.coding.assistant.agent

class QualityCheck(
    private val workspace: ToolWorkspace,
    private val effort: Effort,
    private val aside: Aside,
    private val request: String,
    private val allowed: () -> Int = { effort.reviews },
    private val onCheck: () -> Unit = {},
) {
    private var reviews = 0
    private var runReminders = 0
    private var midway = 0
    private var ranAt = workspace.changes
    private var reviewedAt = workspace.changes
    private var answerChecked = false
    var checked = false
        private set

    fun afterCall(tool: String) {
        if (tool == SHELL) ranAt = workspace.changes
    }

    suspend fun alongTheWay(): String? {
        if (effort.checkEvery == 0 || allowed() == 0 || midway >= MAX_MIDWAY || workspace.changes - reviewedAt < effort.checkEvery) return null
        midway++
        if (workspace.checkpoints.diffs().none { it.filePath.substringAfterLast('.').lowercase() in runnable }) return review(MIDWAY, setOf(WRONG))
        reviewedAt = workspace.changes
        return if (ranAt < workspace.changes) RUN_NOW else null
    }

    suspend fun beforeFinish(reply: String, researched: Boolean): String? {
        if (allowed() == 0 || reply.trimEnd().endsWith('?')) return null
        if (workspace.checkpoints.diffs().isEmpty()) return checkAnswer(researched)
        if (effort.mustRun && ranAt < workspace.changes && runReminders++ < MAX_RUN_REMINDERS) return RUN_IT
        if (reviews >= allowed() || (reviews > 0 && reviewedAt == workspace.changes)) return null
        reviews++
        return review(FINAL, setOf(WRONG, MISSING))
    }

    private suspend fun checkAnswer(researched: Boolean): String? {
        if (!effort.mustResearch || !researched || answerChecked) return null
        answerChecked = true
        val problems = verdict("$ANSWER\n\nThe user's request, word for word:\n$request\n\n$LIST", setOf(WRONG, MISSING))
        return if (problems.isEmpty()) null else "A check of your answer found:\n$problems\nReply with the corrected, complete answer."
    }

    private suspend fun review(stage: String, marks: Set<String>): String? {
        reviewedAt = workspace.changes
        val paths = workspace.checkpoints.diffs().map { it.filePath }
        if (paths.isEmpty()) return null
        val room = (aside.roomInChars(REPLY_TOKENS + INSTRUCTION_TOKENS) - request.length).coerceIn(0, MAX_SHOWN)
        val files = contents(paths, room)
        val problems = verdict(
            "$stage\n\nThe changed files as they are now:\n$files\n\nThe user's request, word for word:\n$request\n\n$LIST", marks,
        )
        return if (problems.isEmpty()) null else "$FOUND\n$problems\n$FIX"
    }

    private fun contents(paths: List<String>, room: Int): String {
        var left = room
        return paths.withIndex().joinToString("\n") { (i, path) ->
            val share = left / (paths.size - i)
            val text = if (share < MIN_SHARE) null else workspace.files.readTextLimited(path, share).getOrNull()
            left -= text?.text?.length ?: 0
            if (text == null) "== $path" else "== $path${if (text.truncated) " (start of the file)" else ""}\n${text.text}"
        }
    }

    private suspend fun verdict(question: String, marks: Set<String>): String {
        checked = true
        onCheck()
        return problemsIn(aside.ask(question, "", REPLY_TOKENS), marks)
    }

    companion object {
        private const val SHELL = "run_shell_command"
        private const val WRONG = "WRONG"
        private const val MISSING = "MISSING"
        private const val MAX_MIDWAY = 6
        private const val MAX_RUN_REMINDERS = 2
        private const val MAX_SHOWN = 24_000
        private const val MIN_SHARE = 200
        private const val REPLY_TOKENS = 600
        private const val INSTRUCTION_TOKENS = 250
        private const val MAX_PROBLEMS = 8
        private const val ANSWER = "Stop and check the answer you just gave against the user's request and the web research."
        private const val FINAL = "Stop and check the finished work as a strict reviewer who did not write it."
        private const val MIDWAY = "Stop and check the work so far as a strict reviewer who did not write it. It is not finished yet."
        private const val LIST =
            "Do not call a tool and do not fix anything now. Go through the request part by part, and through every changed file for " +
                "missing imports, wrong names, wrong results and broken calls. Reply only with one line per part:\n" +
                "OK - the part\n" +
                "WRONG - the file and exactly what is wrong\n" +
                "MISSING - what was asked for and is not there\n" +
                "Name only problems that are still in the files as shown above, never one that was already fixed. Judge only what you can see. Do not invent problems or ask for extras."
        private const val RUN_IT =
            "Nothing has been run since your last change. Before you finish, run the tests, the program or a short check of every " +
                "changed file with run_shell_command, and fix what fails. If it cannot be run here, say why in your answer."
        private const val RUN_NOW =
            "You have changed several things since the last run. Run the tests, the program or a short check of what is done so far with " +
                "run_shell_command now, and fix what fails before you go on."
        private const val FOUND = "A quality check of your work found this:"
        private const val FIX =
            "Look at each point in the real file. Fix what is really wrong now, leave the rest, and then finish with a short answer."
        private val line = Regex("""(?m)^[\s*#>-]*(?:\d+[.)]\s*)?[*_`]*(WRONG|MISSING)\b[*_`]*\s*[-–:]*\s*(.+)$""")
        private val fixed = Regex("""(?i)(?:^|[.;:,(]\s*|\b(?:was|were|is|are|now|already|been)\s+)(?:fixed|corrected|resolved|(?:changed|updated) (?:it )?to|replaced|removed)\b""")
        private val runnable = setOf("py", "js", "mjs", "cjs", "ts", "sh", "rb", "php", "pl", "lua", "c", "cc", "cpp", "go", "rs", "java", "kt")
        private val harmless = Regex("""(?i)^\W*(?:none|nothing|n/a|no (?:problems?|issues?|errors?))\b""")

        fun problemsIn(reply: String, marks: Set<String> = setOf(WRONG, MISSING)): String = line.findAll(reply)
            .filter { it.groupValues[1] in marks && !harmless.containsMatchIn(it.groupValues[2]) && !fixed.containsMatchIn(it.groupValues[2]) }
            .map { "- ${it.groupValues[1]}: ${it.groupValues[2].trim()}" }
            .distinct().take(MAX_PROBLEMS).joinToString("\n")
    }
}
