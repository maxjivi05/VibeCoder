package com.coding.assistant.ai

interface PromptEngine {
    val hasChatTemplate: Boolean

    fun countTokens(text: String): Int

    fun applyChatTemplate(roles: List<String>, contents: List<String>): String?
}
