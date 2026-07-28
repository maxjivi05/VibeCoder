package com.coding.assistant.workspace

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File

/**
 * Clones GitHub repositories using JGit (pure Java). Unlike the native `git`
 * binary, JGit performs the HTTPS transport itself via HttpURLConnection and never
 * spawns a child process, so it is immune to Android's restriction on executing
 * binaries from app-writable storage (which blocks `git-remote-https`).
 */
object RepoCloner {

    data class Progress(val message: String)

    suspend fun clone(
        repoUrl: String,
        targetDir: File,
        token: String?,
        depth: Int = 1,
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.parentFile?.mkdirs()

            val cmd = Git.cloneRepository()
                .setURI(repoUrl)
                .setDirectory(targetDir)
                .setCloneSubmodules(false)

            // Shallow clone when supported (GitHub does).
            if (depth > 0) cmd.setDepth(depth)

            // GitHub PAT auth: username = token, password empty.
            if (!token.isNullOrBlank() && repoUrl.startsWith("https://")) {
                cmd.setCredentialsProvider(UsernamePasswordCredentialsProvider(token, ""))
            }

            cmd.call().use { git ->
                // Identity for any future local commits.
                val cfg = git.repository.config
                cfg.setString("user", null, "name", "VibeCoder")
                cfg.setString("user", null, "email", "agent@vibecoder.local")
                cfg.save()
            }
            Result.success(targetDir)
        } catch (e: Exception) {
            // Clean up a half-written clone so a retry starts fresh.
            runCatching { if (targetDir.exists()) targetDir.deleteRecursively() }
            Result.failure(e)
        }
    }
}
