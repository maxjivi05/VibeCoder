package com.coding.assistant.ai

data class LlamaEngineConfig(
    val modelPath: String,
    val maxTokens: Int = 4096,
    val temperature: Float = 0.2f,
    val topP: Float = 0.95f,
    val topK: Int = 40,
)
