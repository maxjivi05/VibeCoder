package com.coding.assistant.workspace

import com.coding.assistant.agent.tools.SimpleShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class GitAutomation(private val shell: SimpleShell) {
    var autoCommitEnabled: Boolean = false
        private set

    private var lastCommitSummary: String = ""
    private var commitCount: Int = 0

    fun toggleAutoCommit(enabled: Boolean) {
        autoCommitEnabled = enabled
    }

    suspend fun autoCommitIfEnabled(filePath: String, toolName: String): String? {
        if (!autoCommitEnabled) return null

        val file = File(filePath)
        val repoRoot = findGitRoot(file) ?: return "Auto-git: not a git repository"
        val gitDir = File(repoRoot, ".git")

        return withContext(Dispatchers.IO) {
            try {
                if (!gitDir.exists()) {
                    return@withContext "Auto-git: .git not found at $repoRoot"
                }

                val addResult = runGit(repoRoot, "add", "--all")
                if (!addResult.first) {
                    return@withContext "Auto-git: add failed:\n${addResult.second}"
                }

                val statusResult = runGit(repoRoot, "status", "--porcelain")
                if (statusResult.second.isBlank()) {
                    return@withContext "Auto-git: nothing to commit"
                }

                val diffStat = runGit(repoRoot, "diff", "--cached", "--stat")
                val summary = buildCommitMessage(file.name, toolName, diffStat.second)

                val commitResult = runGit(
                    repoRoot, "commit", "-m", summary,
                    "--author", "VibeCoder <agent@vibecoder.local>",
                )

                val output = commitResult.second
                lastCommitSummary = summary
                commitCount++

                if (commitResult.first) {
                    "Auto-git: committed as \"$summary\" (commit #$commitCount)"
                } else {
                    "Auto-git: commit skipped — ${output.take(200)}"
                }
            } catch (e: Exception) {
                "Auto-git: failed — ${e.message}"
            }
        }
    }

    suspend fun ensureGitRepo(repoRoot: File): Boolean = withContext(Dispatchers.IO) {
        try {
            val gitDir = File(repoRoot, ".git")
            if (gitDir.exists()) return@withContext true

            val result = runGit(repoRoot, "init")
            if (result.first) {
                runGit(repoRoot, "config", "user.name", "VibeCoder")
                runGit(repoRoot, "config", "user.email", "agent@vibecoder.local")
                true
            } else {
                false
            }
        } catch (_: Exception) { false }
    }

    suspend fun getWorkingTreeDiff(): String = withContext(Dispatchers.IO) {
        try {
            val repoRoot = findGitRoot(File(".")) ?: return@withContext ""
            val result = runGit(repoRoot, "diff", "--stat")
            result.second
        } catch (_: Exception) { "" }
    }

    private fun findGitRoot(file: File): File? {
        var current = file.parentFile
        while (current != null) {
            if (File(current, ".git").exists()) return current
            current = current.parentFile
        }
        return null
    }

    private fun runGit(repoRoot: File, vararg args: String): Pair<Boolean, String> {
        val result = shell.exec(
            argv = listOf("git", "-C", repoRoot.absolutePath, *args),
            workingDir = repoRoot,
            timeoutSeconds = 120L,
        )
        return Pair(result.exitCode == 0, result.output.trim())
    }

    private fun buildCommitMessage(fileName: String, toolName: String, diffStat: String): String {
        return when {
            toolName == "edit_workspace_file" -> {
                val linesChanged = extractLinesChanged(diffStat)
                "Edit $fileName${linesChanged}"
            }
            else -> "Update via $toolName: $fileName"
        }
    }

    private fun extractLinesChanged(diffStat: String): String {
        val lines = diffStat.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""

        val summaryLine = lines.last()
        if (summaryLine.startsWith(" ") || summaryLine.contains("changed")) {
            return " ($summaryLine)"
        }
        return ""
    }

    fun getLastCommitSummary(): String = lastCommitSummary
    fun getCommitCount(): Int = commitCount

    fun reset() {
        lastCommitSummary = ""
        commitCount = 0
    }
}
