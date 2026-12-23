package com.coding.assistant.agent

import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.ModelOutput

class Aside(
    private val session: ChatSession,
    private val budget: () -> Int,
    private val generate: suspend (prompt: String, maxTokens: Int) -> String,
) {
    private val interpreter = FunctionCallingInterpreter()

    suspend fun ask(question: String, replyStart: String, maxTokens: Int): String {
        val reply = generate(session.buildPrompt(question, think = false, replyStart = replyStart), maxTokens)
        return interpreter.visiblePart(ModelOutput.parse(reply).answer).trim()
    }

    suspend fun isSmallTalk(): Boolean = ask(SMALL_TALK, "Answer: ", 4).trimStart('*', '"', ' ').startsWith("no", ignoreCase = true)

    fun inChat(text: String): Boolean = session.getHistory().any { text in it.content }

    fun roomInChars(maxTokens: Int): Int = (budget() - session.promptTokens() - maxTokens).coerceAtLeast(0) * CHARS_PER_TOKEN

    private companion object {
        const val SMALL_TALK =
            "Look only at the user's last message. Does it ask for something new to be made, changed, checked, explained or found? " +
                "A greeting, thanks, praise, a yes or no, \"go on\" or simple arithmetic does not. Reply with one word: yes or no."
        const val CHARS_PER_TOKEN = 3
    }
}
