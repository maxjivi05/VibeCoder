package com.coding.assistant.workspace

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File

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

            if (depth > 0) cmd.setDepth(depth)

            if (!token.isNullOrBlank() && repoUrl.startsWith("https://")) {
                cmd.setCredentialsProvider(UsernamePasswordCredentialsProvider(token, ""))
            }

            cmd.call().use { git ->
                val cfg = git.repository.config
                cfg.setString("user", null, "name", "VibeCoder")
                cfg.setString("user", null, "email", "agent@vibecoder.local")
                cfg.save()
            }
            Result.success(targetDir)
        } catch (e: Exception) {
            runCatching { if (targetDir.exists()) targetDir.deleteRecursively() }
            Result.failure(e)
        }
    }
}
