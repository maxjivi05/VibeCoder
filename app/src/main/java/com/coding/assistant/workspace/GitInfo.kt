package com.coding.assistant.workspace

import java.io.File

internal object GitInfo {
    fun findRoot(dir: File): File? =
        generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { File(it, ".git").exists() }

    private fun gitDir(rootPath: String): File {
        val entry = File(rootPath, ".git")
        return if (entry.isFile) File(rootPath).resolve(entry.readText().substringAfter("gitdir:").trim()) else entry
    }

    private fun sharedDir(rootPath: String): File {
        val own = gitDir(rootPath)
        val shared = File(own, "commondir")
        return if (shared.isFile) own.resolve(shared.readText().trim()) else own
    }

    fun remoteOf(rootPath: String): String = try {
        val config = File(sharedDir(rootPath), "config")
        if (!config.exists()) "" else {
            Regex("""\[remote "origin"][^\[]*?\n\s*url\s*=\s*(.+)""")
                .find(config.readText())?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    } catch (_: Exception) { "" }

    fun branchOf(rootPath: String): String = try {
        val head = File(gitDir(rootPath), "HEAD")
        if (!head.exists()) "" else {
            val text = head.readText().trim()
            if (text.startsWith("ref:")) text.removePrefix("ref:").trim().removePrefix("refs/heads/")
            else "(detached ${text.take(8)})"
        }
    } catch (_: Exception) { "" }

    @Synchronized
    fun exclude(file: File) {
        runCatching {
            val root = findRoot(file.parentFile ?: return) ?: return
            val path = file.absoluteFile.relativeTo(root).path.replace(Regex("""[\\*?\[]"""), """\\$0""")
            val list = File(sharedDir(root.path), "info/exclude")
            val before = if (list.isFile) list.readText() else ""
            if (before.lineSequence().any { it == "/$path" }) return
            list.parentFile?.mkdirs()
            list.appendText((if (before.isEmpty() || before.endsWith("\n")) "" else "\n") + "/$path\n")
        }
    }

    fun slugOf(remote: String): String = try {
        Regex("""[:/]([\w.-]+)/([\w.-]+?)(?:\.git)?/?$""").find(remote.trim())
            ?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }.orEmpty()
    } catch (_: Exception) { "" }

    fun isGitRepo(rootPath: String): Boolean = File(rootPath, ".git").exists()
}
