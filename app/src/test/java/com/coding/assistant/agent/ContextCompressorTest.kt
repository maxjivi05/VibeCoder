package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressorTest {
    private val compressor = ContextCompressor()

    private fun message(role: MessageRole, text: String, tokens: Int, time: Long) =
        ChatMessage(role = role, content = text, tokenCount = tokens, timestamp = time)

    private fun history(turns: Int): List<ChatMessage> = buildList {
        add(message(MessageRole.SYSTEM, "system prompt", 100, 0))
        repeat(turns) { i ->
            add(message(MessageRole.USER, "user $i", 50, i * 2L + 1))
            add(message(MessageRole.ASSISTANT, "assistant $i", 50, i * 2L + 2))
        }
    }

    private fun prepare(messages: List<ChatMessage>) = compressor.prepareCompression(messages, 500, 6000)

    @Test
    fun `summary survives compression and stays hidden from the chat`() {
        val result = compressor.applyCompression("User is refactoring the auth module.", prepare(history(10)))
        assertTrue(result.summary in result.retainedMessages)
        assertTrue(result.summary.content.contains("refactoring the auth module"))
        assertEquals(MessageRole.USER, result.summary.role)
        assertFalse(result.summary.uiVisible)
    }

    @Test
    fun `compression keeps the system prompt and the newest turns`() {
        val prep = prepare(history(10))
        val result = compressor.applyCompression("summary text", prep)
        assertEquals(1, result.retainedMessages.count { it.role == MessageRole.SYSTEM })
        assertTrue(result.retainedMessages.any { it.content == "user 9" })
        assertTrue(result.retainedMessages.none { it.content == "user 0" })
        assertEquals(10, result.evictedCount)
        assertEquals(MessageRole.USER, prep.toKeep.first().role)
        assertEquals(10L, result.coversUntil)
    }

    @Test
    fun `failed summarization still evicts but says so`() {
        val result = compressor.applyCompression("   ", prepare(history(10)))
        assertTrue(result.summary.content.contains("no longer available"))
    }

    @Test
    fun `a single turn cannot be compressed away`() {
        assertTrue(prepare(history(1)).toSummarize.isEmpty())
    }

    @Test
    fun `an earlier summary is carried into the next one`() {
        val first = compressor.applyCompression("Uses Room.", prepare(history(10)))
        val prep = compressor.prepareCompression(first.retainedMessages, 100, 6000)
        assertTrue(prep.request.contains("EARLIER SUMMARY:\nUses Room."))
    }

    @Test
    fun `an empty summary falls back to what the user asked`() {
        val compressor = ContextCompressor()
        val messages = listOf(
            ChatMessage(role = MessageRole.USER, content = "Build a parser", tokenCount = 10),
            ChatMessage(role = MessageRole.ASSISTANT, content = "Done", tokenCount = 10),
            ChatMessage(role = MessageRole.USER, content = "Now test it", tokenCount = 10),
        )
        val prep = compressor.prepareCompression(messages, 0, 4_000)
        val result = compressor.applyCompression("", prep)
        assertTrue(result.summary.content.contains("Build a parser"))
        assertEquals("Now test it", result.retainedMessages.last().content)
    }
}
