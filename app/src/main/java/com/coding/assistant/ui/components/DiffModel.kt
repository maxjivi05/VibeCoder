package com.coding.assistant.ui.components

data class DiffHunk(
    val filePath: String,
    val hunks: List<DiffLine>,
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
