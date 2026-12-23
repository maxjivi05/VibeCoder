package com.coding.assistant.agent

class RereadGuard(private val workspace: ToolWorkspace) {
    private val read = HashSet<String>()
    private val covered = HashSet<String>()
    private val refused = HashSet<String>()
    private var open: String? = null
    private var progressAtOpen = 0

    fun afterCompression() {
        covered += read
        refused.clear()
        open = null
    }

    fun refusal(call: ToolRegistry.Call): String? {
        if (call.tool.name != "read_file" || call.args.int("startLine") != null) return null
        val path = call.args.word("filePath")?.removePrefix("./") ?: return null
        val waiting = open?.takeIf { it != path && workspace.progress == progressAtOpen }
        if (path in covered && waiting != null && refused.add(path)) {
            return "Not read again: you have read $path before and your notes cover it. You have just read $waiting again " +
                "without using it. Write or change the file that needs $waiting now, then go on with $path."
        }
        read += path
        if (path in covered) {
            open = path
            progressAtOpen = workspace.progress
        }
        return null
    }
}
