package com.coding.assistant.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FileCheckpoints {
    private data class Snapshot(val files: WorkspaceFiles, val path: String, val before: ByteArray?)

    private val current = LinkedHashMap<String, Snapshot>()
    private val _changedFiles = MutableStateFlow<List<String>>(emptyList())
    val changedFiles: StateFlow<List<String>> = _changedFiles

    @Synchronized
    fun beginTurn() {
        current.clear()
        _changedFiles.value = emptyList()
    }

    @Synchronized
    fun capture(files: WorkspaceFiles, path: String): Result<Unit> = runCatching {
        val key = files.fileFor(path)?.path ?: path
        if (key in current) return@runCatching
        val before = if (files.exists(path)) files.readAll(path).getOrThrow() else null
        current[key] = Snapshot(files, path, before)
    }

    @Synchronized
    fun madeThisTurn(files: WorkspaceFiles, path: String): Boolean =
        current[files.fileFor(path)?.path ?: path].let { it != null && it.before == null }

    @Synchronized
    fun publish() {
        _changedFiles.value = changed().map { it.path }
    }

    @Synchronized
    fun diffs(): List<DiffHunk> = current.values.mapNotNull { snapshot ->
        val before = snapshot.before?.decodeToString().orEmpty()
        val after = snapshot.files.contentOrNull(snapshot.path)?.decodeToString().orEmpty()
        if (before == after || '\u0000' in before || '\u0000' in after) null else DiffBuilder.build(snapshot.path, before, after)
    }

    @Synchronized
    fun undo(): Result<List<String>> = runCatching {
        val restored = changed().map { snapshot ->
            if (snapshot.before == null) snapshot.files.delete(snapshot.path)
            else snapshot.files.writeAll(snapshot.path, snapshot.before).getOrThrow()
            snapshot.path
        }
        current.clear()
        _changedFiles.value = emptyList()
        restored
    }

    private fun changed(): List<Snapshot> =
        current.values.filterNot { it.files.contentOrNull(it.path).contentEquals(it.before) }

    private fun WorkspaceFiles.contentOrNull(path: String): ByteArray? =
        if (isFile(path)) readAll(path).getOrNull() else null
}
