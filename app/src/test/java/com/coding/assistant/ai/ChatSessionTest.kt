package com.coding.assistant.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeEngine(
    override val architecture: String = "",
    private val render: ((List<String>, List<String>) -> String?)? = null,
) : PromptEngine {
    var lastRoles: List<String> = emptyList()
    var lastContents: List<String> = emptyList()
    override fun countTokens(text: String): Int = text.length / 4
    override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? {
        lastRoles = roles; lastContents = contents
        return render?.invoke(roles, contents)
    }
}

class ChatSessionTest {
    private val repoContext = """
        Project name: VibeCoder
        Absolute path: /data/projects/VibeCoder
        Git remote (origin): https://github.com/maxjivi05/VibeCoder.git
        GitHub repository: maxjivi05/VibeCoder
        Current branch: main
        => This IS the repository currently linked to this session.
        Indexed files: 63
    """.trimIndent()

    private fun systemPromptOf(session: ChatSession): String =
        session.getHistory().first { it.role == MessageRole.SYSTEM }.content

    @Test
    fun `linked repository identity reaches the system prompt`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.setWorkspaceContext(repoContext)
        val prompt = systemPromptOf(session)

        assertTrue("remote missing", prompt.contains("https://github.com/maxjivi05/VibeCoder.git"))
        assertTrue("slug missing", prompt.contains("maxjivi05/VibeCoder"))
        assertTrue("branch missing", prompt.contains("main"))
        assertTrue(
            "prompt must tell the model to answer repo questions from this section",
            prompt.contains("never reply that no repository is linked"),
        )
    }

    @Test
    fun `with no workspace the model is told to say so rather than guess`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.setWorkspaceContext("No active workspace.")
        val prompt = systemPromptOf(session)
        assertTrue(prompt.contains("No project folder is open"))
        assertTrue(prompt.contains("do not guess at a repository name"))
    }

    @Test
    fun `prompt forbids asserting nonexistence and mandates research`() {
        val prompt = systemPromptOf(ChatSession(FakeEngine(), contextWindow = 8192))
        assertTrue(prompt.contains("execute_web_research"))
        assertTrue(prompt.contains("Not recognizing a name"))
        assertTrue(prompt.contains("doesn't exist"))
    }

    @Test
    fun `system prompt is never shown in the chat transcript`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.addUserMessage("hi")
        assertEquals(1, session.messages.value.size)
        assertEquals(MessageRole.USER, session.messages.value.first().role)
    }

    @Test
    fun `tool call is rendered once in the prompt`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.addUserMessage("list files")
        session.addAssistantMessage(
            "Let me look.",
            listOf(FunctionCall("1", "run_shell_command", """{"command":"ls"}""")),
        )
        val prompt = session.buildPrompt()
        val conversation = prompt.substringAfter("<|im_start|>user")
        assertEquals(1, Regex(Regex.escape("""{"command":"ls"}""")).findAll(conversation).count())
        assertFalse("call must not also be re-emitted as a tag", conversation.contains("<|tool_call|>"))
    }

    @Test
    fun `only the current turn emits media markers`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.addUserMessage("what is this?", listOf("/tmp/old.png"))
        session.addAssistantMessage("A cat.")
        session.addUserMessage("and now?", listOf("/tmp/new.png"))

        assertEquals(listOf("/tmp/new.png"), session.collectMediaPaths())
        val markers = Regex(Regex.escape(ChatTemplates.MEDIA_MARKER))
            .findAll(session.buildPrompt()).count()
        assertEquals("marker count must equal bitmap count", 1, markers)
    }

    @Test
    fun `trimming keeps the system prompt and lands on a user turn`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        repeat(5) { i ->
            session.addUserMessage("question $i ".repeat(50))
            session.addAssistantMessage("answer $i ".repeat(50))
            session.addToolResult("", "tool output $i ".repeat(50))
        }
        session.ensureFitsContext(1200)

        val history = session.getHistory()
        assertEquals("system prompt must survive", 1, history.count { it.role == MessageRole.SYSTEM })
        val firstNonSystem = history.first { it.role != MessageRole.SYSTEM }
        assertEquals("must resume on a turn boundary", MessageRole.USER, firstNonSystem.role)
        assertTrue("oldest turns should have been evicted", history.size < 16)
    }

    @Test
    fun `newest user turn is never evicted`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        repeat(5) { i -> session.addUserMessage("old question $i ".repeat(50)) }
        session.addUserMessage("THE ACTUAL QUESTION")
        session.ensureFitsContext(10)

        val history = session.getHistory()
        assertTrue(
            "last user turn must be retained",
            history.any { it.content == "THE ACTUAL QUESTION" },
        )
    }

    @Test
    fun `model template receives alternating supported roles`() {
        val fake = FakeEngine() { _, _ -> "RENDERED" }
        val session = ChatSession(fake, contextWindow = 8192)
        session.addUserMessage("build it")
        session.addAssistantMessage("ok", listOf(FunctionCall("1", "run_shell_command", "{}")))
        session.addToolResult("1", "exit 0")

        assertEquals("RENDERED", session.buildPrompt())
        assertTrue(fake.lastRoles.all { it in setOf("system", "user", "assistant") })
        assertEquals(
            "consecutive same-role turns must be merged",
            fake.lastRoles.size,
            fake.lastRoles.zipWithNext().count { (a, b) -> a != b } + 1,
        )
    }

    @Test
    fun `gemma 4 uses its own turn markers`() {
        val session = ChatSession(FakeEngine(architecture = "gemma4"), contextWindow = 8192)
        session.addUserMessage("hello")
        val prompt = session.buildPrompt()
        assertTrue(prompt.startsWith("<|turn>system\n"))
        assertTrue(prompt.endsWith("<|turn>user\nhello<turn|>\n<|turn>model\n"))
    }

    @Test
    fun `task state is always the last thing before the reply`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        session.taskState = { "Goal: ship it" }
        session.addUserMessage("go")
        assertTrue(session.buildPrompt().endsWith("Goal: ship it<|im_end|>\n<|im_start|>assistant\n"))
        assertFalse(session.getHistory().any { "ship it" in it.content })
    }

    @Test
    fun `trimming the model history leaves the visible chat alone`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        repeat(5) { i -> session.addUserMessage("question $i ".repeat(50)) }
        session.ensureFitsContext(10)
        assertEquals(5, session.messages.value.size)
        assertTrue(session.getHistory().size < 6)
    }

    @Test
    fun `restore keeps the summary and only the messages after it`() {
        val session = ChatSession(FakeEngine(), contextWindow = 8192)
        val old = ChatMessage(role = MessageRole.USER, content = "old", timestamp = 1)
        val new = ChatMessage(role = MessageRole.USER, content = "new", timestamp = 5)
        session.restore(listOf(old, new), ChatMessage(role = MessageRole.USER, content = "SUMMARY", uiVisible = false), 3)
        assertEquals(listOf("SUMMARY", "new"), session.getHistory().drop(1).map { it.content })
        assertEquals(listOf("old", "new"), session.messages.value.map { it.content })
    }
}
