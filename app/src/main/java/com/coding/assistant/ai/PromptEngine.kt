package com.coding.assistant.ai

interface PromptEngine {
    val architecture: String

    fun countTokens(text: String): Int

    fun applyChatTemplate(roles: List<String>, contents: List<String>): String?
}
