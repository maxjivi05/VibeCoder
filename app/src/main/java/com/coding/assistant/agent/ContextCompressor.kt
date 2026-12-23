package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.db.ContextSnapshotEntity

class ContextCompressor {
    data class CompressionPrep(
        val systemMessages: List<ChatMessage>,
        val toSummarize: List<ChatMessage>,
        val toKeep: List<ChatMessage>,
        val request: String,
        val tokensBefore: Int,
    )

    data class CompressionResult(
        val summary: ChatMessage,
        val retainedMessages: List<ChatMessage>,
        val evictedCount: Int,
        val coversUntil: Long,
    )

    fun prepareCompression(messages: List<ChatMessage>, keepTokens: Int, requestChars: Int): CompressionPrep {
        val system = messages.filter { it.role == MessageRole.SYSTEM }
        val chat = messages.filter { it.role != MessageRole.SYSTEM }
        val split = splitIndex(chat, keepTokens)
        val old = chat.take(split)
        return CompressionPrep(
            systemMessages = system,
            toSummarize = old,
            toKeep = chat.drop(split),
            request = if (old.isEmpty()) "" else buildRequest(old, requestChars),
            tokensBefore = messages.sumOf { it.tokenCount },
        )
    }

    private fun splitIndex(chat: List<ChatMessage>, keepTokens: Int): Int {
        val turns = chat.indices.filter { chat[it].role == MessageRole.USER && chat[it].uiVisible }
        var split = turns.lastOrNull() ?: return 0
        for (start in turns.asReversed().drop(1)) {
            if (chat.subList(start, chat.size).sumOf { it.tokenCount } > keepTokens) break
            split = start
        }
        return if (chat.take(split).all(::isSummary)) 0 else split
    }

    fun isSummary(message: ChatMessage): Boolean = message.content.startsWith(SUMMARY_PREFIX)

    fun summaryMessage(text: String, evicted: Int): ChatMessage = ChatMessage(
        role = MessageRole.USER,
        content = if (text.isBlank()) {
            "$SUMMARY_PREFIX: ($evicted earlier messages were dropped to free context; their details are no longer available.)"
        } else {
            "$SUMMARY_PREFIX:\n${text.trim()}"
        },
        uiVisible = false,
    )

    fun applyCompression(summary: String, prep: CompressionPrep): CompressionResult {
        val message = summaryMessage(summary, prep.toSummarize.size)
            .let { if (summary.isBlank()) it.copy(content = "${it.content}\n${outline(prep)}".trimEnd()) else it }
        return CompressionResult(
            summary = message.copy(tokenCount = message.content.length / 4),
            retainedMessages = prep.systemMessages + message.copy(tokenCount = message.content.length / 4) + prep.toKeep,
            evictedCount = prep.toSummarize.size,
            coversUntil = prep.toSummarize.filterNot(::isSummary).maxOfOrNull { it.timestamp } ?: 0L,
        )
    }

    private fun outline(prep: CompressionPrep): String {
        val previous = prep.toSummarize.firstOrNull(::isSummary)?.content?.substringAfter('\n', "").orEmpty()
        val asked = prep.toSummarize.filter { it.role == MessageRole.USER && it.uiVisible && !isSummary(it) }
            .takeLast(MAX_OUTLINE).joinToString("\n") { "- User asked: ${clip(it.content, 200)}" }
        return listOf(clip(previous, 1500), asked).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun buildRequest(old: List<ChatMessage>, maxChars: Int): String {
        val previous = old.firstOrNull(::isSummary)?.content?.substringAfter('\n', "")?.take(maxChars / 3).orEmpty()
        val room = maxChars - previous.length
        val lines = ArrayDeque<String>()
        var used = 0
        for (message in old.filterNot(::isSummary).asReversed()) {
            val line = describe(message)
            if (line.isEmpty()) continue
            if (used + line.length > room) break
            lines.addFirst(line)
            used += line.length
        }
        return buildString {
            if (previous.isNotBlank()) appendLine("EARLIER SUMMARY:\n$previous\n")
            appendLine("CONVERSATION:")
            lines.forEach(::appendLine)
            appendLine()
            append("Write the summary now.")
        }
    }

    private fun describe(message: ChatMessage): String = when (message.role) {
        MessageRole.USER -> "User: ${clip(message.content, 1200)}"
        MessageRole.ASSISTANT -> listOf(
            message.content.takeIf { it.isNotBlank() }?.let { "Assistant: ${clip(it, 800)}" }.orEmpty(),
            message.toolCalls.joinToString("\n") { "Called ${it.name} ${clip(it.arguments, 240)}" },
        ).filter { it.isNotBlank() }.joinToString("\n")
        MessageRole.TOOL -> "Result: ${clip(message.toolResult ?: message.content, 300)}"
        MessageRole.SYSTEM -> ""
    }

    private fun clip(text: String, max: Int): String = if (text.length <= max) text else text.take(max) + "..."

    fun buildSnapshotEntity(
        sessionId: String,
        result: CompressionResult,
        prep: CompressionPrep,
        tokensAfter: Int,
        utilizationBefore: Float,
    ) = ContextSnapshotEntity(
        sessionId = sessionId,
        compressedSummary = result.summary.content.substringAfter('\n', ""),
        messagesEvicted = result.evictedCount,
        tokensBefore = prep.tokensBefore,
        tokensAfter = tokensAfter,
        utilizationBefore = utilizationBefore,
        coversUntilMs = result.coversUntil,
    )

    companion object {
        private const val MAX_OUTLINE = 12
        const val SUMMARY_PREFIX = "[Context summary of earlier conversation]"
        const val INSTRUCTIONS =
            "You compress a coding conversation so work can continue without it. Write at most 300 words of plain " +
                "notes. Keep: the user's goal and preferences, decisions and their reasons, exact file paths, " +
                "function names, commands and error messages that still matter, what is finished and what is left. " +
                "Leave out greetings and anything already resolved. Never invent details."
    }
}
