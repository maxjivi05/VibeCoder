package com.coding.assistant.ui.components

/**
 * Shared data models for the interactive diff viewer.
 * Used by both AgentLoop (diff computation) and DiffSheet (rendering).
 */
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
