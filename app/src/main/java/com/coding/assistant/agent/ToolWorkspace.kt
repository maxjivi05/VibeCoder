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
    @Volatile var progress: Int = 0
        private set

    @Volatile var changes: Int = 0
        private set

    fun isOwnNewFile(path: String): Boolean = isInsideProject(path) && checkpoints.madeThisTurn(files, path)

    fun advance() {
        progress++
    }

    fun isInsideProject(path: String): Boolean {
        val file = files.fileFor(path) ?: return files.isDocumentPath(path)
        val root = files.rootDir ?: return false
        return runCatching { file.canonicalFile.startsWith(root.canonicalFile) }.getOrDefault(false)
    }

    fun write(path: String, content: String): Result<Unit> {
        val existed = files.exists(path)
        val differs = !existed || files.readText(path).getOrNull() != content
        checkpoints.capture(files, path).onFailure { return Result.failure(it) }
        return files.writeText(path, content).onSuccess {
            if (differs && (project == null || isInsideProject(path))) {
                changes++
                advance()
            }
            memory.update { it.withFile(relative(path), if (existed) "edited" else "created") }
        }
    }

    fun writeBytes(path: String, content: ByteArray): Result<Unit> {
        val existed = files.exists(path)
        checkpoints.capture(files, path).onFailure { return Result.failure(it) }
        return files.writeAll(path, content).onSuccess {
            advance()
            memory.update { it.withFile(relative(path), if (existed) "edited" else "created") }
        }
    }

    fun unreadBeside(read: List<String>): List<String> {
        val known = (read + memory.value.files.keys).mapNotNull { files.fileFor(it) }.toSet()
        return read.mapNotNull { files.fileFor(it) }.groupBy { it.parentFile }
            .filterValues { it.size > 1 }
            .flatMap { (folder, seen) ->
                val types = seen.map { it.extension }
                folder?.listFiles().orEmpty().filter { it.isFile && it.extension in types && it.length() > 0 && it !in known }
            }
            .map { relative(it.path) }.sorted().take(MAX_UNREAD)
    }

    fun remember(file: File) {
        if (project != null && !file.isDirectory && isInsideProject(file.path)) checkpoints.capture(files, relative(file.path))
    }

    private fun relative(path: String): String {
        val root = files.rootDir ?: return path
        val file = files.fileFor(path) ?: return path
        return if (file.startsWith(root)) file.relativeTo(root).path else file.path
    }

    private companion object {
        const val MAX_UNREAD = 20
    }
}
