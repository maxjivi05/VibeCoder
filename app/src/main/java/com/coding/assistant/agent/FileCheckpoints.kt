package com.coding.assistant.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FileCheckpoints {
    private data class Snapshot(val files: WorkspaceFiles, val path: String, val before: String?)

    private val current = LinkedHashMap<String, Snapshot>()
    private val _changedFiles = MutableStateFlow<List<String>>(emptyList())
    val changedFiles: StateFlow<List<String>> = _changedFiles

    @Synchronized
    fun beginTurn() {
        current.clear()
        _changedFiles.value = emptyList()
    }

    @Synchronized
    fun capture(files: WorkspaceFiles, path: String) {
        val key = files.fileFor(path)?.path ?: path
        if (key in current) return
        val before = if (files.exists(path)) files.readText(path).getOrNull() ?: return else null
        current[key] = Snapshot(files, path, before)
    }

    @Synchronized
    fun publish() {
        _changedFiles.value = current.values
            .filter { it.files.readTextOrNull(it.path) != it.before }
            .map { it.path }
    }

    @Synchronized
    fun undo(): Result<List<String>> = runCatching {
        val restored = current.values.map { snapshot ->
            if (snapshot.before == null) snapshot.files.delete(snapshot.path)
            else snapshot.files.writeText(snapshot.path, snapshot.before).getOrThrow()
            snapshot.path
        }
        current.clear()
        _changedFiles.value = emptyList()
        restored
    }

    private fun WorkspaceFiles.readTextOrNull(path: String): String? =
        if (exists(path)) readText(path).getOrNull() else null
}
