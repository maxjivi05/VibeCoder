package com.coding.assistant.agent

class StepLimit(private val workspace: ToolWorkspace) {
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

    fun enoughGathered(): String? {
        if (workspace.progress != progressSeen) {
            progressSeen = workspace.progress
            lastProgress = taken
        }
        val gathered = taken - lastProgress
        return if (gathered > 0 && gathered % GATHER == 0) GATHERED else null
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

    private companion object {
        const val FIRST = 40
        const val MORE = 20
        const val MOST = 120
        const val GATHER = 15
        const val GATHERED =
            "You have read and looked up enough. If a file should be made or changed, write or edit it with your next call. " +
                "If the user asked a question, answer it now."
        const val MAX_STUCK = 2
        const val STUCK =
            "You were repeating yourself without getting anywhere. Do not make the last call again. Take the next open step: " +
                "change a file, try something new, or answer the user if everything is done."
        const val MAX_CUT_REPLIES = 2
        const val CUT_OFF =
            "Your reply was cut off because it was too long. If work is left, call the next tool now without explaining " +
                "first. If you were only answering, finish the answer in a few lines."
    }
}
