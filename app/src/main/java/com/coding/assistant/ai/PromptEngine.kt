package com.coding.assistant.ai

/**
 * The slice of the inference engine that prompt construction actually needs.
 *
 * [GemmaSession] depends on this rather than on [LlamaEngine] directly so prompt building —
 * templates, token budgeting, media markers — can be exercised without loading the native
 * llama.cpp library.
 */
interface PromptEngine {
    /** True when the loaded model ships a chat template llama.cpp can render. */
    val hasChatTemplate: Boolean

    /** Exact token count from the model's vocab, or a chars/4 estimate if none is loaded. */
    fun countTokens(text: String): Int

    /** Render a conversation with the model's own template, or null to use the fallback. */
    fun applyChatTemplate(roles: List<String>, contents: List<String>): String?
}
