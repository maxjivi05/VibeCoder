package com.coding.assistant.workspace

import java.io.File

internal object GitInfo {
    fun remoteOf(rootPath: String): String = try {
        val config = File(File(rootPath, ".git"), "config")
        if (!config.exists()) "" else {
            Regex("""\[remote "origin"][\s\S]*?url\s*=\s*(.+)""")
                .find(config.readText())?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    } catch (_: Exception) { "" }

    fun branchOf(rootPath: String): String = try {
        val head = File(File(rootPath, ".git"), "HEAD")
        if (!head.exists()) "" else {
            val text = head.readText().trim()
            if (text.startsWith("ref:")) text.removePrefix("ref:").trim().removePrefix("refs/heads/")
            else "(detached ${text.take(8)})"
        }
    } catch (_: Exception) { "" }

    fun slugOf(remote: String): String = try {
        Regex("""[:/]([\w.-]+)/([\w.-]+?)(?:\.git)?/?$""").find(remote.trim())
            ?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }.orEmpty()
    } catch (_: Exception) { "" }

    fun isGitRepo(rootPath: String): Boolean = File(rootPath, ".git").exists()
}
