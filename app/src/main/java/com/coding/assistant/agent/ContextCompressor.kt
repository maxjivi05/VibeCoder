package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.db.ContextSnapshotEntity

class ContextCompressor {
    data class CompressionPrep(
        val systemMessages: List<ChatMessage>,
        val toSummarize: List<ChatMessage>,
        val toKeep: List<ChatMessage>,
        val summarizationPrompt: String,
        val tokensBefore: Int,
    )

    data class CompressionResult(
        val summary: String,
        val retainedMessages: List<ChatMessage>,
        val tokenSavings: Int,
        val evictedCount: Int,
        val tokensAfter: Int,
    )

    companion object {
        private const val COMPRESSION_RATIO = 0.50f
        const val SUMMARY_PREFIX = "[Context summary of earlier conversation]"
    }

    fun estimateTokens(messages: List<ChatMessage>): Int = messages.sumOf { msg ->
        if (msg.tokenCount > 0) msg.tokenCount
        else msg.content.length / 4 + msg.toolCalls.size * 20
    }

    fun estimateTokensString(text: String): Int = text.length / 4

    fun prepareCompression(messages: List<ChatMessage>): CompressionPrep {
        val systemMessages = messages.filter { it.role == MessageRole.SYSTEM }
        val nonSystemMessages = messages.filter { it.role != MessageRole.SYSTEM }

        val tokensBefore = estimateTokens(messages)

        if (nonSystemMessages.isEmpty()) {
            return CompressionPrep(
                systemMessages = systemMessages,
                toSummarize = emptyList(),
                toKeep = nonSystemMessages,
                summarizationPrompt = "",
                tokensBefore = tokensBefore,
            )
        }

        val splitIndex = (nonSystemMessages.size * COMPRESSION_RATIO).toInt().coerceAtLeast(1)
        val toSummarize = nonSystemMessages.take(splitIndex)
        val toKeep = nonSystemMessages.drop(splitIndex)

        val prompt = buildSummarizationPrompt(toSummarize)

        return CompressionPrep(
            systemMessages = systemMessages,
            toSummarize = toSummarize,
            toKeep = toKeep,
            summarizationPrompt = prompt,
            tokensBefore = tokensBefore,
        )
    }

    fun applyCompression(summary: String, prep: CompressionPrep): CompressionResult {
        val text = summary.trim()
        val retained = if (text.isEmpty()) {
            val notice = ChatMessage(
                role = MessageRole.USER,
                content = "$SUMMARY_PREFIX: (${prep.toSummarize.size} earlier messages were " +
                    "dropped to free context; their details are no longer available.)",
                tokenCount = 40,
                uiVisible = false,
            )
            prep.systemMessages + notice + prep.toKeep
        } else {
            val summaryMessage = ChatMessage(
                role = MessageRole.USER,
                content = "$SUMMARY_PREFIX:\n$text",
                tokenCount = estimateTokensString(text) + 16,
                uiVisible = false,
            )
            prep.systemMessages + summaryMessage + prep.toKeep
        }

        val tokensAfter = estimateTokens(retained)

        return CompressionResult(
            summary = text,
            retainedMessages = retained,
            tokenSavings = prep.tokensBefore - tokensAfter,
            evictedCount = prep.toSummarize.size,
            tokensAfter = tokensAfter,
        )
    }

    private fun buildSummarizationPrompt(toSummarize: List<ChatMessage>): String {
        val sb = StringBuilder()
        sb.appendLine("You are a context compression assistant. Your job is to condense")
        sb.appendLine("the following conversation history into a single dense paragraph")
        sb.appendLine("that preserves ALL of the following information:")
        sb.appendLine()
        sb.appendLine("  - What file changes were made and why")
        sb.appendLine("  - What tool invocations happened and their results")
        sb.appendLine("  - Key decisions and rationale")
        sb.appendLine("  - Outstanding tasks or bugs mentioned")
        sb.appendLine("  - User's coding goals and preferences")
        sb.appendLine()
        sb.appendLine("CONVERSATION HISTORY:")
        sb.appendLine()

        for (msg in toSummarize) {
            when (msg.role) {
                MessageRole.USER -> sb.appendLine("[User]: ${msg.content}")
                MessageRole.ASSISTANT -> {
                    sb.appendLine("[Assistant]: ${msg.content}")
                    for (call in msg.toolCalls) {
                        sb.appendLine("[Tool Call: ${call.name}] args: ${call.arguments}")
                    }
                }
                MessageRole.TOOL -> sb.appendLine("[Tool Result]: ${msg.toolResult ?: msg.content}")
                MessageRole.SYSTEM -> {}
            }
        }

        sb.appendLine()
        sb.appendLine("Now produce a concise, information-dense summary that could replace")
        sb.appendLine("the entire conversation above without losing critical context.")
        sb.append("Compressed Summary:")

        return sb.toString()
    }

    fun buildSnapshotEntity(
        sessionId: String,
        result: CompressionResult,
        prep: CompressionPrep,
        utilizationBefore: Float,
    ): ContextSnapshotEntity {
        return ContextSnapshotEntity(
            sessionId = sessionId,
            compressedSummary = result.summary,
            messagesEvicted = result.evictedCount,
            tokensBefore = prep.tokensBefore,
            tokensAfter = result.tokensAfter,
            utilizationBefore = utilizationBefore,
        )
    }
}
