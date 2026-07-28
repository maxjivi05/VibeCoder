package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressorTest {

    private val compressor = ContextCompressor()

    private fun history(turns: Int): List<ChatMessage> = buildList {
        add(ChatMessage(MessageRole.SYSTEM, "system prompt", tokenCount = 100))
        repeat(turns) { i ->
            add(ChatMessage(MessageRole.USER, "user $i", tokenCount = 50))
            add(ChatMessage(MessageRole.ASSISTANT, "assistant $i", tokenCount = 50))
        }
    }

    /**
     * Regression: the summary was emitted as a SYSTEM message and the caller rebuilt the
     * session turn by turn, skipping SYSTEM — so a full summarization generation ran and
     * its output was silently discarded, leaving compression as plain truncation.
     */
    @Test
    fun `summary survives compression`() {
        val prep = compressor.prepareCompression(history(10))
        val result = compressor.applyCompression("User is refactoring the auth module.", prep)

        val summary = result.retainedMessages.firstOrNull {
            it.content.contains(ContextCompressor.SUMMARY_PREFIX)
        }
        assertTrue("summary message must be present", summary != null)
        assertTrue(summary!!.content.contains("refactoring the auth module"))
        assertEquals("must be evictable, not pinned as SYSTEM", MessageRole.USER, summary.role)
        assertTrue("summary is context, not chat", !summary.uiVisible)
    }

    @Test
    fun `compression retains the system prompt and the newer half`() {
        val prep = compressor.prepareCompression(history(10))
        val result = compressor.applyCompression("summary text", prep)

        assertEquals(1, result.retainedMessages.count { it.role == MessageRole.SYSTEM })
        assertTrue(result.retainedMessages.any { it.content == "user 9" })
        assertTrue(result.retainedMessages.none { it.content == "user 0" })
        assertEquals(10, result.evictedCount)
        assertTrue("compression must free tokens", result.tokenSavings > 0)
    }

    /** An empty summary must be reported as lost detail, not silently pretended away. */
    @Test
    fun `failed summarization still evicts but says so`() {
        val prep = compressor.prepareCompression(history(10))
        val result = compressor.applyCompression("   ", prep)
        val notice = result.retainedMessages.first {
            it.content.contains(ContextCompressor.SUMMARY_PREFIX)
        }
        assertTrue(notice.content.contains("no longer available"))
    }

    /** Real per-message counts must be used, not a flat chars/4 guess. */
    @Test
    fun `token estimate uses recorded counts`() {
        val msgs = listOf(
            ChatMessage(MessageRole.USER, "x", tokenCount = 500),
            ChatMessage(MessageRole.ASSISTANT, "y", tokenCount = 250),
        )
        assertEquals(750, compressor.estimateTokens(msgs))
    }
}
