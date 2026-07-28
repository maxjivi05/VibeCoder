package com.coding.assistant.ai

/**
 * Load-time configuration for [LlamaEngine].
 *
 * [maxTokens] is the engine's REAL token capacity (n_ctx) — the KV cache is allocated for
 * it and it is the number both the prompt budget and the generation reserve are derived
 * from. Sizing it to device RAM happens at the call site.
 */
data class LlamaEngineConfig(
    val modelPath: String,
    val maxTokens: Int = 4096,
    val temperature: Float = 0.2f,
    val topP: Float = 0.95f,
    val topK: Int = 40,
)
