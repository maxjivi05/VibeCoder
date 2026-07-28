package com.coding.assistant.ui

/**
 * A file the user has attached but not yet sent. Attachments are staged (shown as a
 * chip above the input) and only handed to the model when the user hits Send, together
 * with whatever text they typed.
 *
 * - [kind] "image"/"audio" are passed to the engine as media (encoded by the mmproj).
 * - [kind] "file" is not media; [textPreview] (if set) is inlined into the message text.
 */
data class StagedAttachment(
    val path: String,
    val name: String,
    val kind: String,            // "image" | "audio" | "file"
    val textPreview: String? = null,
)
