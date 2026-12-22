package com.coding.assistant.agent

data class DiffHunk(
    val filePath: String,
    val hunks: List<DiffLine>,
    val added: Int = 0,
    val removed: Int = 0,
)

data class DiffLine(
    val type: DiffLineType,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val content: String,
)

enum class DiffLineType {
    UNCHANGED,
    ADDITION,
    DELETION,
    HEADER,
}
