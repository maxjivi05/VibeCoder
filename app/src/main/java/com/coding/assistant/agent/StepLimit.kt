package com.coding.assistant.agent

import com.coding.assistant.ai.LlamaEngine

class StepLimit(private val workspace: ToolWorkspace, private val reads: Int? = null) {
    private val planBefore = workspace.memory.value.agentSteps
    private var limit = FIRST
    private var progressAtCheck = workspace.progress
    private var reminded = false
    private var cutReplies = 0
    private var timesStuck = 0
    private var progressSeen = workspace.progress
    private var lastProgress = 0

    var taken = 0
        private set

    fun next(): Boolean {
        if (taken >= limit) {
            if (limit >= MOST || workspace.progress == progressAtCheck) return false
            progressAtCheck = workspace.progress
            limit += MORE
        }
        taken++
        return true
    }

    val mustAnswer: Boolean get() = reads != null && gathered() > reads + 2

    fun enoughGathered(): String? = gathered().let { if (it > 0 && it % (reads ?: GATHER) == 0) GATHERED else null }

    private fun gathered(): Int {
        if (workspace.progress != progressSeen) {
            progressSeen = workspace.progress
            lastProgress = taken
        }
        return taken - lastProgress
    }

    fun wayOut(): String? = STUCK.takeIf { timesStuck++ < MAX_STUCK }

    fun reasonToGoOn(reply: String, cutOff: Boolean): String? = when {
        cutOff && cutReplies++ < MAX_CUT_REPLIES -> CUT_OFF
        cutOff -> null
        else -> unfinished(reply)
    }

    private fun unfinished(reply: String): String? {
        val steps = workspace.memory.value.agentSteps
        val open = steps.filter { it.open }
        val untouched = steps == planBefore && open.none { it.kind == TaskKind.USER }
        if (reminded || open.isEmpty() || untouched || reply.trimEnd().endsWith('?')) return null
        reminded = true
        return "Your plan still has unfinished steps:\n${open.joinToString("\n") { "- ${it.text}" }}\n" +
            "Do them now. If they are already done, mark them with update_plan and finish."
    }

    companion object {
        const val LOG_READS = 4
        const val ANSWER_START = "**"
        const val ANSWER_NOW = "Answer the user's request now, from what you have read. Say what is still a guess. Do not call a tool."

        fun withStart(result: LlamaEngine.GenerationResult, start: String): LlamaEngine.GenerationResult {
            val written = result.reply?.content ?: result.text
            if (start.isEmpty() || written.isBlank()) return result
            return result.copy(text = start + result.text, reply = result.reply?.copy(content = start + result.reply.content))
        }

        private const val FIRST = 40
        private const val MORE = 20
        private const val MOST = 120
        private const val GATHER = 15
        private const val GATHERED =
            "You have read and looked up enough. If a file should be made or changed, write or edit it with your next call. " +
                "If the user asked a question, answer it now."
        private const val MAX_STUCK = 2
        private const val STUCK =
            "You were repeating yourself without getting anywhere. Do not make the last call again. Take the next open step: " +
                "change a file, try something new, or answer the user if everything is done."
        private const val MAX_CUT_REPLIES = 2
        private const val CUT_OFF =
            "Your reply was cut off because it was too long. If work is left, call the next tool now without explaining " +
                "first. If you were only answering, finish the answer in a few lines."
    }
}
