package com.coding.assistant.ui

data class StagedAttachment(
    val path: String,
    val name: String,
    val kind: String,
    val textPreview: String? = null,
)
