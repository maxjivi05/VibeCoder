package com.coding.assistant.ai

interface PromptEngine {
    val architecture: String

    val supportsTools: Boolean

    fun countTokens(text: String): Int

    fun prepareChat(messages: String, tools: String, think: Boolean = true): String?

    fun applyChatTemplate(roles: List<String>, contents: List<String>): String?
}
