package com.coding.assistant.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

class ToolWorkspace {
    @Volatile var files: WorkspaceFiles = WorkspaceFiles(null, null, "")
    @Volatile var project: File? = null
    @Volatile var resultLimit: Int = 6_000
    @Volatile var sandboxed: Boolean = false

    val checkpoints = FileCheckpoints()
    val memory = MutableStateFlow(TaskMemory())

    fun isInsideProject(path: String): Boolean {
        val file = files.fileFor(path) ?: return files.isDocumentPath(path)
        val root = files.rootDir ?: return false
        return runCatching { file.canonicalFile.startsWith(root.canonicalFile) }.getOrDefault(false)
    }

    fun write(path: String, content: String): Result<Unit> {
        val existed = files.exists(path)
        checkpoints.capture(files, path).onFailure { return Result.failure(it) }
        return files.writeText(path, content).onSuccess {
            memory.update { it.withFile(relative(path), if (existed) "edited" else "created") }
        }
    }

    fun remember(file: File) {
        if (project != null && !file.isDirectory && isInsideProject(file.path)) checkpoints.capture(files, relative(file.path))
    }

    private fun relative(path: String): String {
        val root = files.rootDir ?: return path
        val file = files.fileFor(path) ?: return path
        return if (file.startsWith(root)) file.relativeTo(root).path else file.path
    }
}
