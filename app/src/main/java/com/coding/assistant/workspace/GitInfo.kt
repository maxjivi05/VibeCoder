package com.coding.assistant.workspace

import java.io.File

/**
 * Reads repository identity straight off disk — no git binary, no Context.
 *
 * This is the information the assistant needs to answer "which repo is linked?", so it is
 * kept as pure functions that can be unit-tested against a real `.git` directory.
 */
internal object GitInfo {

    /** The `origin` remote URL, or "" when the folder isn't a git repo / has no origin. */
    fun remoteOf(rootPath: String): String = try {
        val config = File(File(rootPath, ".git"), "config")
        if (!config.exists()) "" else {
            Regex("""\[remote "origin"][\s\S]*?url\s*=\s*(.+)""")
                .find(config.readText())?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    } catch (_: Exception) { "" }

    /** Current branch from .git/HEAD, "(detached …)" when not on one, "" when not a repo. */
    fun branchOf(rootPath: String): String = try {
        val head = File(File(rootPath, ".git"), "HEAD")
        if (!head.exists()) "" else {
            val text = head.readText().trim()
            if (text.startsWith("ref:")) text.substringAfterLast('/')
            else "(detached ${text.take(8)})"
        }
    } catch (_: Exception) { "" }

    /** "owner/repo" from an https or ssh remote URL, or "" if it doesn't look like one. */
    fun slugOf(remote: String): String = try {
        Regex("""[:/]([\w.-]+)/([\w.-]+?)(?:\.git)?/?$""").find(remote.trim())
            ?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }.orEmpty()
    } catch (_: Exception) { "" }

    fun isGitRepo(rootPath: String): Boolean = File(rootPath, ".git").exists()
}
