package com.coding.assistant.agent

class SeenResults(private val workspace: ToolWorkspace) {
    private var progress = workspace.progress
    private val calls = HashSet<String>()
    private val results = HashSet<String>()

    fun clear() {
        calls.clear()
        results.clear()
    }

    fun check(tool: String, args: String, result: String): String? {
        if (workspace.progress != progress) {
            progress = workspace.progress
            clear()
        }
        val sameCall = !calls.add("$tool $args $result")
        val sameResult = result.length >= SHORT && !results.add("$tool $result")
        return when {
            sameCall -> SAME_CALL
            sameResult -> SAME_RESULT
            else -> null
        }
    }

    private companion object {
        const val SHORT = 80
        const val SAME_CALL =
            "(You already made this exact call and got this same result. Use it, try something different, or answer the user.)"
        const val SAME_RESULT =
            "(This is the same result as before, so asking in another way will not help. Make a change, or take another step.)"
    }
}
