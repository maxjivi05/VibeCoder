package com.coding.assistant.agent

import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.FunctionCall
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.ai.PromptEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressorTest {
    private val compressor = ContextCompressor()

    private fun message(role: MessageRole, text: String, tokens: Int, time: Long) =
        ChatMessage(role = role, content = text, tokenCount = tokens, timestamp = time, uiVisible = role == MessageRole.USER)

    private fun history(turns: Int): List<ChatMessage> = buildList {
        add(message(MessageRole.SYSTEM, "system prompt", 100, 0))
        repeat(turns) { i ->
            add(message(MessageRole.USER, "user $i", 50, i * 2L + 1))
            add(message(MessageRole.ASSISTANT, "assistant $i", 50, i * 2L + 2))
        }
    }

    private fun longTurn(steps: Int): List<ChatMessage> = buildList {
        add(message(MessageRole.SYSTEM, "system prompt", 100, 0))
        add(message(MessageRole.USER, "old question", 50, 1))
        add(message(MessageRole.ASSISTANT, "old answer", 50, 2))
        add(message(MessageRole.USER, "the request", 50, 3).copy(mediaPaths = listOf("/a.jpg")))
        repeat(steps) { i -> addAll(step(i, "read_file", """{"filePath":"f$i"}""", "contents $i")) }
    }

    private fun step(i: Int, tool: String, args: String, result: String) = listOf(
        message(MessageRole.ASSISTANT, "", 20, i * 2L + 10).copy(toolCalls = listOf(FunctionCall("$i", tool, args))),
        message(MessageRole.TOOL, result, 200, i * 2L + 11),
    )

    private fun plan(messages: List<ChatMessage>, keep: Int = 500) = compressor.plan(messages, keep)!!

    @Test
    fun `old turns are replaced by notes and the newest stay`() {
        val result = compressor.apply("Uses Room.", plan(history(10)))
        assertEquals(1, result.messages.count { it.role == MessageRole.SYSTEM })
        assertTrue(result.messages.any { it.content == "user 9" })
        assertTrue(result.messages.none { it.content == "user 0" })
        val notes = result.messages.single(compressor::isSummary)
        assertTrue("Uses Room." in notes.content)
        assertFalse(notes.uiVisible)
        assertEquals(10, result.evictedCount)
        assertEquals(10L, result.coversUntil)
    }

    @Test
    fun `a long running request keeps its text and attachments and the latest steps`() {
        val result = compressor.apply("Found the port.", plan(longTurn(10)))
        val texts = result.messages.map { it.content }
        assertEquals("the request", texts[1])
        assertEquals(listOf("/a.jpg"), result.messages[1].mediaPaths)
        assertEquals(MessageRole.ASSISTANT, result.messages[2].role)
        assertEquals("contents 9", texts[texts.lastIndex - 1])
        assertTrue("the notes are the last thing the model reads", compressor.isSummary(result.messages.last()))
        assertFalse("contents 0" in texts)
        assertFalse("old question" in texts)
    }

    @Test
    fun `the saved notes include the request so a reopened chat can go on`() {
        assertTrue("the request" in compressor.apply("notes", plan(longTurn(10))).savedSummary)
        assertFalse("user 9" in compressor.apply("notes", plan(history(10))).savedSummary)
    }

    @Test
    fun `the files already read are listed across several rounds`() {
        val first = compressor.apply("notes", plan(longTurn(4), 200)).messages
        assertTrue(first.single(compressor::isSummary).content.contains("Files read so far: f0, f1, f2\n"))
        val more = first + step(7, "read_file", """{"filePath":"./f7"}""", "x") + step(8, "read_file", """{"filePath":"f1"}""", "x")
        val second = compressor.apply("notes", plan(more, 200)).messages.single(compressor::isSummary).content
        assertTrue(second, "Files read so far: f0, f1, f2, f3, f7\n" in second)
    }

    @Test
    fun `earlier findings are kept word for word while done and left are replaced`() {
        val first = compressor.apply("- a: port 80\n\nDone: read a\n\n**Left:** b", plan(longTurn(4), 200)).messages
        val more = first + step(7, "read_file", """{"filePath":"f7"}""", "x") + step(8, "read_file", """{"filePath":"f8"}""", "x")
        val again = compressor.apply("- b: port 81\nDone: read a, b\nLeft: write\nMemory is almost full. Everything", plan(more, 200))
        val notes = again.messages.single(compressor::isSummary).content
        assertTrue(notes, "Findings:\n- a: port 80\n- b: port 81\n\nDone: read a, b\nLeft: write\n\nFiles read" in notes)
        assertFalse("Left:** b" in notes || "almost full" in notes)
        val shorter = compressor.apply("- short", plan(more, 200), keepEarlier = false).messages.single(compressor::isSummary).content
        assertFalse("port 80" in shorter)
        assertTrue("port 80" in compressor.apply("", plan(more, 200), keepEarlier = false).messages.single(compressor::isSummary).content)
    }

    @Test
    fun `the request is repeated once however often the notes are renewed`() {
        val compressor = ContextCompressor { listOf("z") }
        val first = compressor.apply("- one", plan(longTurn(4), 200)).messages
        assertTrue("not read yet: z\n" in first.last().content)
        val more = first + step(7, "read_file", """{"filePath":"f7"}""", "x") + step(8, "read_file", """{"filePath":"f8"}""", "x")
        val again = compressor.apply("- two", compressor.plan(more, 200)!!).messages.last().content
        assertEquals(2, again.split("the request").size)
        assertTrue(again, "- one\n- two\n\nFiles read" in again)
    }

    @Test
    fun `there is nothing to replace in a short chat or a first step`() {
        assertNull(compressor.plan(history(1), 0))
        assertNull(compressor.plan(longTurn(1).filterNot { it.content.startsWith("old") }, 0))
    }

    @Test
    fun `notes alone are not summarised again`() {
        val once = compressor.apply("notes", plan(history(2), 0)).messages
        assertNull(compressor.plan(once, 0))
    }

    @Test
    fun `without notes from the model the steps are listed instead`() {
        val notes = compressor.apply(" ", plan(longTurn(10))).messages.single(compressor::isSummary).content
        assertTrue("read_file" in notes && "f0" in notes && "contents 0" in notes)
    }

    @Test
    fun `only older copies of the same file are dropped`() {
        val long = "x".repeat(200)
        val messages = listOf(message(MessageRole.USER, "go", 5, 1)) +
            step(1, "read_file", """{"filePath":"a"}""", "first $long") +
            step(2, "read_file", """{"filePath":"b"}""", "other $long") +
            step(3, "read_file", """{"filePath":"a","startLine":90}""", "part $long") +
            step(4, "read_file", """{"filePath":"./a"}""", "second $long")
        val kept = compressor.dropStale(messages).map { it.content.substringBefore(' ') }.filter { it.isNotEmpty() }
        assertEquals(listOf("go", "(older", "other", "part", "second"), kept)
    }

    @Test
    fun `a shorter look at a file does not replace the full copy`() {
        val messages = step(1, "read_file", """{"filePath":"a"}""", "full " + "x".repeat(200)) +
            step(2, "read_file", """{"filePath":"a","lineCount":5}""", "few " + "x".repeat(200))
        assertEquals(messages, compressor.dropStale(messages))
        assertTrue(compressor.dropStale(messages.takeLast(2) + messages.take(2))[1].content.startsWith("(older"))
    }

    @Test
    fun `code in the findings is not taken for a heading`() {
        val notes = compressor.apply("- a.css:\n  left: 10px;\nDone: x", plan(longTurn(4), 200)).messages.single(compressor::isSummary).content
        assertTrue("  left: 10px;\n\nDone: x" in notes)
    }

    @Test
    fun `a failed read or write does not replace a good copy`() {
        val messages = step(1, "read_file", """{"filePath":"a"}""", "good " + "x".repeat(200)) +
            step(2, "read_file", """{"filePath":"a"}""", "Error: gone") +
            step(3, "write_file", """{"filePath":"a","content":"y"}""", "Error: denied")
        assertEquals(messages, compressor.dropStale(messages))
    }

    private class Engine : PromptEngine {
        override val architecture = ""
        override val supportsTools = false
        override fun countTokens(text: String) = text.length / 4
        override fun prepareChat(messages: String, tools: String, think: Boolean): String? = null
        override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? = null
    }

    private fun session(files: (Int) -> String) = ChatSession(Engine(), contextWindow = 16_384).apply {
        addUserMessage("the request")
        repeat(12) { i ->
            addAssistantMessage("", listOf(FunctionCall("$i", "read_file", """{"filePath":"${files(i)}"}""")))
            addToolResult("$i", "contents $i " + "x".repeat(2_000))
        }
    }

    @Test
    fun `the model writes the notes from the full conversation`() = runBlocking {
        val session = session { "f$it" }
        val budget = session.promptTokens()
        var asked = ""
        val outcome = compressor.compact(session, budget) { prompt, _ -> asked = prompt; "port is 80\n<tool_call>\n<function=read_file>" }
        assertTrue("contents 0" in asked && "contents 11" in asked && ContextCompressor.INSTRUCTIONS in asked)
        assertTrue(outcome!!.tokensAfter < budget * 0.6)
        assertTrue(asked.endsWith("assistant\nFindings:\n"))
        val prompt = session.buildPrompt()
        assertFalse("a call after the notes is not part of them", "<tool_call>" in prompt)
        assertTrue("port is 80" in prompt && "the request" in prompt && "contents 11" in prompt)
        assertFalse("contents 0" in prompt)
    }

    @Test
    fun `dropping old copies is enough when one file was read again and again`() = runBlocking {
        val session = session { "same" }
        val outcome = compressor.compact(session, session.promptTokens()) { _, _ -> error("no notes needed") }
        assertNull(outcome!!.result)
        assertTrue("contents 11" in session.buildPrompt())
    }

    @Test
    fun `nothing happens while there is room`() = runBlocking {
        val session = session { "f$it" }
        assertNull(compressor.compact(session, session.promptTokens() * 2) { _, _ -> error("not needed") })
    }
}
