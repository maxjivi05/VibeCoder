package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.workspace.RepoCloner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class CloneGitHubRepo : AgentTool {
    /** Shared shell — used only to resolve the default target directory (cwd). */
    var shell: SimpleShell? = null

    override val name: String = "clone_github_repository"
    override val description: String =
        "Clone a GitHub repository into a local directory. Cloning uses a built-in pure-Java " +
        "git implementation (no external git binary needed). If targetDir is omitted, the repo " +
        "is cloned as a subfolder of the current working directory, keeping repos organized."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "repoUrl" to ToolProperty(type = "string", description = "HTTPS URL of the GitHub repository"),
            "targetDir" to ToolProperty(type = "string", description = "Optional absolute path to clone into; defaults to <cwd>/<repoName>"),
        ),
        required = listOf("repoUrl"),
    )

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val repoUrl = args["repoUrl"]?.toString()?.trim()
                ?: return@withContext ToolResult.Error("Missing required arg: repoUrl")

            if (!repoUrl.startsWith("https://github.com/") && !repoUrl.startsWith("https://")) {
                return@withContext ToolResult.Error("Invalid URL. Provide an https:// GitHub repository URL.")
            }

            val repoName = repoUrl.trimEnd('/').substringAfterLast("/").removeSuffix(".git").ifBlank { "repo" }
            val cwd = shell?.getWorkingDir() ?: System.getProperty("java.io.tmpdir") ?: "."
            val targetDir = args["targetDir"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?: File(cwd, repoName).absolutePath
            val targetFile = File(targetDir)

            // Already cloned? Report it rather than clobbering.
            if (File(targetFile, ".git").exists()) {
                return@withContext ToolResult.Success("Repository already present at $targetDir.")
            }

            val token = runCatching {
                com.coding.assistant.MainApplication.instance.gitCredentialManager.getGitHubToken()
            }.getOrNull()

            val result = RepoCloner.clone(repoUrl, targetFile, token)
            if (result.isSuccess) {
                val fileCount = targetFile.walkTopDown().count() - 1
                val dirSize = targetFile.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                ToolResult.Success(
                    "Successfully cloned $repoUrl to $targetDir\nFiles: $fileCount, Size: ${dirSize / 1024} KB"
                )
            } else {
                val raw = result.exceptionOrNull()?.message ?: "unknown error"
                ToolResult.Error("Git clone failed: ${raw.replace(token ?: " nomatch", "***")}")
            }
        } catch (e: Exception) {
            ToolResult.Error("Clone failed: ${e.message}")
        }
    }
}
