package com.coding.assistant.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ModelReply(
    val content: String = "",
    val thinking: String = "",
    val calls: List<Call> = emptyList(),
) {
    @Serializable
    data class Call(val name: String, val arguments: String)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): ModelReply? = runCatching { json.decodeFromString<ModelReply>(text) }.getOrNull()
    }
}
