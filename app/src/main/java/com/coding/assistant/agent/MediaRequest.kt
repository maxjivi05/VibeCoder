package com.coding.assistant.agent

import kotlinx.serialization.Serializable

@Serializable
enum class MediaKind(val extension: String) { IMAGE("png"), VIDEO("mp4"), SPEECH("wav"), MUSIC("wav"), EFFECT("wav") }

@Serializable
data class MediaRequest(
    val kind: MediaKind,
    val prompt: String,
    val path: String,
    val width: Int = 0,
    val height: Int = 0,
    val seconds: Int = 0,
    val language: String = "",
    val voice: String = "",
    val lyrics: String = "",
) {
    companion object {
        const val FEMALE = "female"
        const val MALE = "male"
    }
}
