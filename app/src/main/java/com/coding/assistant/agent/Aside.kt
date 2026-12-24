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

    suspend fun isSmallTalk(message: String): Boolean = isPlainSum(message) ||
        ask("$JUDGE\n<<<\n${message.take(MAX_MESSAGE)}\n>>>\n$SMALL_TALK", "Answer: ", 8).trimStart('*', '"', ' ').startsWith("no", ignoreCase = true)

    fun inChat(text: String): Boolean = session.getHistory().any { text in it.content }

    fun roomInChars(maxTokens: Int): Int = (budget() - session.promptTokens() - maxTokens).coerceAtLeast(0) * CHARS_PER_TOKEN

    companion object {
        private const val JUDGE = "Do not answer this message from the user, only judge it:"
        private const val SMALL_TALK =
            "Does it ask for something new to be made, changed, checked, explained or found? " +
                "A greeting, thanks, praise, a yes or no, \"go on\" or simple arithmetic does not. Reply with one word: yes or no."
        private const val MAX_MESSAGE = 1_200
        private const val CHARS_PER_TOKEN = 3
        private const val MAX_SUM = 80
        private val sum = Regex("""\d\s*(?:[+*×÷]|plus|minus|times|divided by)\s*\d|^[\d\s.,+*/×÷−()=?-]*\d\s*[/−-]\s*\d[\d\s.,+*/×÷−()=?-]*$""", RegexOption.IGNORE_CASE)

        fun isPlainSum(message: String): Boolean = message.length <= MAX_SUM && sum.containsMatchIn(message)
    }
}
