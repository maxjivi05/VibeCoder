package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.MessageRole

class ContextCompressor(
    private val timing: CompactionTiming = CompactionTiming(),
    private val unread: (read: List<String>) -> List<String> = { emptyList() },
) {
    data class Plan(
        val system: List<ChatMessage>,
        val evicted: List<ChatMessage>,
        val request: ChatMessage?,
        val kept: List<ChatMessage>,
    )

    data class Result(
        val messages: List<ChatMessage>,
        val savedSummary: String,
        val evictedCount: Int,
        val coversUntil: Long,
    )

    data class Outcome(val result: Result?, val tokensBefore: Int, val tokensAfter: Int)

    suspend fun compact(
        session: ChatSession,
        budget: Int,
        force: Boolean = false,
        doneSteps: Int = 0,
        idle: Boolean = false,
        onSummarise: () -> Unit = {},
        generate: suspend (prompt: String, maxTokens: Int) -> String,
    ): Outcome? {
        val before = session.promptTokens()
        val due = timing.due(before, budget, doneSteps)
        if (!force && !(if (idle) timing.worthItWhileIdle(before, budget) else due)) return null
        val history = session.getHistory()
        val current = dropStale(history)
        if (current != history) {
            session.replaceHistory(current)
            session.recountTokens()
            if (!force && session.promptTokens() < budget * ENOUGH_AFTER_STALE) {
                timing.compacted(session.promptTokens())
                return Outcome(null, before, session.promptTokens())
            }
        }
        val notesRoom = (budget / 6).coerceIn(MIN_SUMMARY, MAX_SUMMARY)
        val fixed = session.systemTokenCount() + session.countTokens(findingsIn(session.getHistory())) + notesRoom
        val plan = plan(session.getHistory(), if (force) 0 else timing.keep(budget, fixed)) ?: return null
        onSummarise()
        val earlier = findingsIn(plan.evicted)
        val full = session.countTokens(earlier) > budget * FINDINGS_SHARE
        val ask = if (earlier.isEmpty() || full) INSTRUCTIONS else "$INSTRUCTIONS\n$ONLY_NEW"
        val notes = Aside(session, { budget }, generate).ask(ask, NOTES_START, notesRoom)
        val result = apply(notes, plan, keepEarlier = !full)
        session.replaceHistory(result.messages)
        session.recountTokens()
        timing.compacted(session.promptTokens())
        return Outcome(result, before, session.promptTokens())
    }

    fun plan(messages: List<ChatMessage>, keepTokens: Int): Plan? {
        val (system, chat) = messages.partition { it.role == MessageRole.SYSTEM }
        val turns = chat.indices.filter { chat[it].role == MessageRole.USER && chat[it].uiVisible }
        val current = turns.lastOrNull() ?: return null
        var split = current
        for (start in turns.asReversed().drop(1)) {
            if (tokens(chat, start) > keepTokens) break
            split = start
        }
        val step = if (split == current && tokens(chat, current) > keepTokens) firstKeptStep(chat, current, keepTokens) else null
        val plan = if (step == null) Plan(system, chat.take(split), null, chat.drop(split))
        else Plan(system, chat.take(step).filterIndexed { i, _ -> i != current }, chat[current], chat.drop(step))
        return plan.takeUnless { it.evicted.all(::isSummary) }
    }

    private fun tokens(chat: List<ChatMessage>, from: Int): Int = chat.subList(from, chat.size).sumOf { it.tokenCount }

    private fun firstKeptStep(chat: List<ChatMessage>, current: Int, keepTokens: Int): Int? {
        val steps = (current + 1 until chat.size).filter { chat[it].role == MessageRole.ASSISTANT }
        val first = steps.firstOrNull { tokens(chat, it) <= keepTokens } ?: steps.lastOrNull()
        return first?.takeIf { it > steps.first() }
    }

    fun apply(notes: String, plan: Plan, keepEarlier: Boolean = true): Result {
        val own = echoes.fold(notes) { text, echo -> text.substringBefore(echo) }.trim()
        val split = status.find(own)?.range?.first ?: own.length
        val earlier = if (keepEarlier || own.isEmpty()) findingsIn(plan.evicted) else ""
        val fresh = own.take(split).ifBlank { if (own.isEmpty()) outline(plan) else "" }
        val findings = (earlier.lines() + fresh.lines()).map { it.trimEnd() }.filter { it.isNotBlank() }.distinct()
        val text = listOf(
            if (findings.isEmpty()) "" else NOTES_START + findings.joinToString("\n"), own.drop(split).trim(), filesRead(plan.evicted),
        ).filter { it.isNotEmpty() }.joinToString("\n\n")
        val summary = summaryMessage(if (plan.request == null) text else listOf(text, repeated(plan.request), GO_ON).joinToString("\n\n"))
        return Result(
            messages = if (plan.request == null) plan.system + summary + plan.kept
            else plan.system + plan.request + plan.kept + summary,
            savedSummary = if (plan.request == null) text else "The user's request: ${clip(plan.request.content, 4000)}\n\n$text",
            evictedCount = plan.evicted.size,
            coversUntil = plan.evicted.filterNot(::isSummary).maxOfOrNull { it.timestamp } ?: 0L,
        )
    }

    private fun repeated(request: ChatMessage): String = "$REQUEST ${clip(request.content, MAX_REPEATED)}"

    fun isSummary(message: ChatMessage): Boolean = message.content.startsWith(SUMMARY_PREFIX)

    fun summaryMessage(text: String): ChatMessage =
        ChatMessage(role = MessageRole.USER, content = "$SUMMARY_PREFIX\n${text.trim()}", uiVisible = false)

    private fun findingsIn(evicted: List<ChatMessage>): String {
        val notes = evicted.lastOrNull(::isSummary)?.content?.substringAfter('\n', "") ?: return ""
        val text = echoes.fold(notes) { rest, echo -> rest.substringBefore(echo) }
        return text.take(status.find(text)?.range?.first ?: text.length).replaceFirst(NOTES_START, "").trim()
    }

    private fun filesRead(evicted: List<ChatMessage>): String {
        val earlier = evicted.filter(::isSummary).flatMap { it.content.substringAfterLast(FILES_READ, "").substringBefore('\n').split(", ") }
        val paths = evicted.flatMap { it.toolCalls }.filter { it.name == READ }
            .mapNotNull { ToolRegistry.parseArgs(it.arguments)?.word("filePath")?.removePrefix("./") }
        val all = (earlier + paths).filter { it.isNotBlank() }.distinct().takeLast(MAX_FILES_READ)
        if (all.isEmpty()) return ""
        val missing = unread(all)
        return FILES_READ + all.joinToString(", ") + if (missing.isEmpty()) "" else "\n$NOT_READ${missing.joinToString(", ")}"
    }

    private fun outline(plan: Plan): String {
        val lines = plan.evicted.filterNot(::isSummary).map(::describe).filter { it.isNotBlank() }
        return lines.takeLast(MAX_OUTLINE).joinToString("\n")
    }

    private fun describe(message: ChatMessage): String = when (message.role) {
        MessageRole.USER -> "The user asked: ${clip(message.content, 300)}"
        MessageRole.ASSISTANT -> listOf(
            clip(message.content, 300),
            message.toolCalls.joinToString("\n") { "Called ${it.name} ${clip(it.arguments, 160)}" },
        ).filter { it.isNotBlank() }.joinToString("\n")
        MessageRole.TOOL -> "Result: ${clip(message.content, 200)}"
        MessageRole.SYSTEM -> ""
    }

    private fun clip(text: String, max: Int): String = if (text.length <= max) text else text.take(max) + "..."

    fun dropStale(messages: List<ChatMessage>): List<ChatMessage> {
        val out = messages.toMutableList()
        val newer = HashSet<String>()
        for (at in messages.indices.reversed()) {
            val message = messages[at]
            if (message.role != MessageRole.ASSISTANT) continue
            for (n in message.toolCalls.indices.reversed()) {
                val result = messages.getOrNull(at + n + 1)?.takeIf { it.role == MessageRole.TOOL } ?: continue
                if (result.content.startsWith("Error")) continue
                val call = message.toolCalls[n]
                val args = ToolRegistry.parseArgs(call.arguments) ?: continue
                val path = args.word("filePath")?.removePrefix("./") ?: continue
                if (call.name == WRITE && !args.flag("append")) newer += path
                if (call.name != READ) continue
                val part = "$path\n${args.int("startLine") ?: 1}"
                val lines = "$part\n${args.int("lineCount") ?: "all"}"
                if ((path in newer || "$part\nall" in newer || lines in newer) && result.content.length > STALE.length) {
                    out[at + n + 1] = result.copy(content = STALE, toolResult = STALE)
                }
                newer += lines
            }
        }
        return out
    }

    companion object {
        private const val READ = "read_file"
        private const val WRITE = "write_file"
        private const val ENOUGH_AFTER_STALE = 0.6f
        private const val FINDINGS_SHARE = 0.25f
        private const val MIN_SUMMARY = 500
        private const val MAX_SUMMARY = 1000
        private const val MAX_OUTLINE = 40
        private const val MAX_FILES_READ = 40
        private const val FILES_READ = "Files read so far: "
        private const val NOT_READ = "In the same folders, not read yet: "
        private const val REQUEST = "The user's request again, word for word:"
        private const val MAX_REPEATED = 2000
        private const val STALE = "(older copy of this file removed; a newer one follows)"
        private const val NOTES_START = "Findings:\n"
        private const val MEMORY_FULL = "Memory is almost full."
        private const val GO_ON_START = "Go on with the first open item"
        private const val GO_ON =
            "$GO_ON_START under Left, following every detail of the user's request. Read only the file it needs, change it in the very next call, " +
                "then take the next item. Do not read finished or unrelated files again."
        const val SUMMARY_PREFIX = "[Your notes on the work so far. The steps they cover were removed to free space.]"
        const val INSTRUCTIONS =
            "$MEMORY_FULL Everything above except the user's request is about to be deleted. " +
                "Do not call a tool now. Reply only with notes in plain text that let you finish the work without it:\n" +
                "- Findings: every fact, value, name, signature and error found so far that the work still needs, " +
                "written out exactly, with its file. For code you are going to change, copy the exact lines.\n" +
                "- Done: what is finished, with file paths.\n" +
                "- Left: what remains, in order. Check the project's file list for files not looked at yet.\n" +
                "One short line per finding, without reasoning or repetition. Never invent anything."
        private const val ONLY_NEW =
            "Your earlier findings are kept as they are, so under Findings write only what is new. Write Done and Left in full."
        private val status = Regex("""(?m)^[\s*#-]*(?:Done|DONE|Left|LEFT)\b[*\s]*:""")
        private val echoes = listOf(MEMORY_FULL, GO_ON_START, FILES_READ, NOT_READ, REQUEST)
    }
}
