package com.coding.assistant.agent

import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.ai.PromptEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EffortTest {
    @get:Rule val folder = TemporaryFolder()

    private val session = ChatSession(
        object : PromptEngine {
            override val architecture = ""
            override val supportsTools = false
            override fun countTokens(text: String) = text.length / 4
            override fun prepareChat(messages: String, tools: String, think: Boolean): String? = null
            override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? = null
        },
        contextWindow = 32_768,
    )
    private val prompts = ArrayList<String>()
    private var replies = ArrayDeque<String>()
    private val searched = ArrayList<String>()
    private var page: ToolResult = ToolResult.Success("raw page text ".repeat(200))
    private val aside = Aside(session, { 24_000 }) { prompt, _ -> prompts += prompt; replies.removeFirstOrNull().orEmpty() }
    private val base by lazy { folder.newFolder("research") }
    private val research by lazy { Research(base, aside) { searched += it; page }.apply { use("chat") } }
    private val workspace = ToolWorkspace()

    @Before
    fun setUp() {
        val root = folder.newFolder("project")
        workspace.files = WorkspaceFiles(null, null, root.path)
        workspace.project = root
    }

    private fun check(effort: Effort) = QualityCheck(workspace, effort, aside, "build it")

    @Test
    fun `search queries are read from lists and none means no search`() {
        assertEquals(listOf("kotlin flow", "room migration"), Research.parseQueries("1. \"kotlin flow\"\n- room migration\n* Kotlin Flow"))
        assertTrue(Research.parseQueries("NONE").isEmpty())
        assertTrue(Research.parseQueries("None.").isEmpty())
    }

    @Test
    fun `plain sums need no work`() {
        assertTrue(Aside.isPlainSum("What is 6 times 7? Reply with the number only."))
        assertTrue(Aside.isPlainSum("12+30"))
        assertTrue(Aside.isPlainSum("100 / 4 - 3 = ?"))
        assertFalse(Aside.isPlainSum("Make a 1080x720 banner"))
        assertFalse(Aside.isPlainSum("Fix lines 10-20 before 2026-12-24"))
        assertFalse(Aside.isPlainSum("What is new in Kotlin 2.5.0?"))
    }

    @Test
    fun `requests about own accounts are not looked up`() {
        assertTrue(Research.isPrivate("PRIVATE"))
        assertTrue(Research.isPrivate("\n**Private**."))
        assertFalse(Research.isPrivate("private fields in kotlin"))
        assertFalse(Research.isPrivate("NONE"))
    }

    @Test
    fun `research is shortened, stored for the chat and listed until it is deleted`() = runBlocking {
        replies = ArrayDeque(listOf("a one\nb two\nc three\nd four", "- fact A", "- fact B", "- fact C"))
        val note = research.begin(Effort.VERY_HIGH, "make a thing")!!
        assertEquals(listOf("a one", "b two", "c three"), searched)
        assertTrue("- fact A" in note && "- fact C" in note)
        assertFalse("the page itself stays out of the chat", "raw page text" in note)
        assertEquals(6, File(base, "chat").list()!!.size)
        assertTrue("raw page text" in File(base, "chat/1-a-one-full.txt").readText())
        assertTrue("3-c-three.md" in research.index())
        session.addUserMessage("make a thing")
        session.addNote(note)
        assertEquals("nothing to list while the notes are in the chat", "", research.index())
        session.reset()

        research.use("other")
        assertEquals("", research.index())
        research.use("chat")
        assertTrue("1-a-one.md" in research.index())
        session.addNote(research.recall()!!)
        assertEquals("the short notes come back as text, so no file has to be opened", "", research.index())
        assertNull(research.recall())
        research.delete("chat")
        assertEquals("", research.index())
        assertFalse(File(base, "chat").exists())
        assertTrue(base.isDirectory)
    }

    @Test
    fun `low searches once and skips small talk, high effort does not skip a real task`() = runBlocking {
        replies = ArrayDeque(listOf("first query\nsecond query", "- x"))
        assertNotNull(research.begin(Effort.LOW, "do it"))
        assertEquals(listOf("first query"), searched)
        replies = ArrayDeque(listOf("NONE"))
        assertNull(research.begin(Effort.LOW, "Write a parser for the config format we use here"))
        replies = ArrayDeque(listOf("No.", "yes"))
        assertTrue(aside.isSmallTalk("hello"))
        assertFalse(aside.isSmallTalk("hello"))
        replies = ArrayDeque(listOf("NONE", "- y"))
        assertNotNull(research.begin(Effort.VERY_HIGH, "Write a parser for the config format we use here"))
        assertEquals("Write a parser for the config format we use here", searched.last())
    }

    @Test
    fun `without internet the work goes on after one try`() = runBlocking {
        page = ToolResult.Error("No search engine could be reached")
        replies = ArrayDeque(listOf("a one\nb two\nc three"))
        assertTrue("could be reached" in research.begin(Effort.VERY_HIGH, "make a thing")!!)
        assertEquals(1, searched.size)
        assertEquals("", research.index())
    }

    @Test
    fun `follow-up research is limited by effort`() = runBlocking {
        replies = ArrayDeque(listOf("one query", "- a", "two query", "- b"))
        assertNull(research.followUp(Effort.LOW, "it fails"))
        assertNotNull(research.followUp(Effort.HIGH, "it fails"))
        assertNull(research.followUp(Effort.HIGH, "it fails"))
    }

    @Test
    fun `the model cannot search forever`() = runBlocking {
        replies = ArrayDeque(listOf("NONE"))
        research.begin(Effort.MEDIUM, "x")
        repeat(Effort.MEDIUM.webCalls) { assertNull(research.refusal(Effort.MEDIUM)) }
        assertNotNull(research.refusal(Effort.MEDIUM))
    }

    @Test
    fun `low effort never reviews`() = runBlocking {
        workspace.write("a.py", "x").getOrThrow()
        assertNull(check(Effort.LOW).beforeFinish("done", true))
        assertTrue(prompts.isEmpty())
    }

    @Test
    fun `medium reviews once and passes on what is wrong`() = runBlocking {
        val quality = check(Effort.MEDIUM)
        workspace.write("a.py", "print(re.sub())").getOrThrow()
        replies = ArrayDeque(listOf("OK - prints\nWRONG - a.py: re is not imported\nMISSING - the readme\nWRONG - none"))
        val note = quality.beforeFinish("done", false)!!
        assertTrue("print(re.sub())" in prompts.single() && "build it" in prompts.single())
        assertTrue("re is not imported" in note && "the readme" in note && "OK - prints" !in note && "WRONG: none" !in note)
        workspace.write("a.py", "import re").getOrThrow()
        assertNull(quality.beforeFinish("done", false))
    }

    @Test
    fun `high effort asks to run the work and reviews again after a fix`() = runBlocking {
        val quality = check(Effort.HIGH)
        workspace.write("a.py", "1").getOrThrow()
        assertTrue("run_shell_command" in quality.beforeFinish("done", false)!!)
        quality.afterCall("run_shell_command")
        replies = ArrayDeque(listOf("WRONG - a.py: bad", "OK - all"))
        assertNotNull(quality.beforeFinish("done", false))
        workspace.write("a.py", "2").getOrThrow()
        quality.afterCall("run_shell_command")
        assertNull(quality.beforeFinish("done", false))
        assertEquals(2, prompts.size)
    }

    @Test
    fun `very high effort also checks along the way`() = runBlocking {
        val quality = check(Effort.VERY_HIGH)
        replies = ArrayDeque(listOf("OK - a\nMISSING - b is not started\nWRONG - a.py: typo"))
        listOf("a.md", "b.md").forEach { workspace.write(it, "1").getOrThrow(); assertNull(quality.alongTheWay()) }
        workspace.write("c.md", "1").getOrThrow()
        val note = quality.alongTheWay()!!
        assertTrue("typo" in note)
        assertFalse("open work is not a mistake", "not started" in note)
        assertNull(quality.alongTheWay())
        assertNull(check(Effort.HIGH).alongTheWay())
    }

    @Test
    fun `code is run along the way instead of judged by eye`() = runBlocking {
        val quality = check(Effort.VERY_HIGH)
        fun change(vararg names: String) = names.forEach { workspace.write(it, "x${workspace.changes}").getOrThrow() }
        change("a.py", "b.py", "c.py")
        assertTrue("run_shell_command" in quality.alongTheWay()!!)
        change("a.py", "b.py", "c.py")
        quality.afterCall("run_shell_command")
        assertNull(quality.alongTheWay())
        assertTrue(prompts.isEmpty())
    }

    @Test
    fun `problems that were already fixed are not reported again`() {
        val reply = "WRONG - a.py: used `<=`. Changed to `<`.\nWRONG - b.py: minutes map to 6. Fixed to 60.\nWRONG - c.py: the pass was removed\n" +
            "WRONG - d.py: `removed` is never set"
        assertEquals("- WRONG: d.py: `removed` is never set", QualityCheck.problemsIn(reply))
    }

    @Test
    fun `a question to the user is not reviewed and answers are checked against research`() = runBlocking {
        val quality = check(Effort.VERY_HIGH)
        assertNull(quality.beforeFinish("Which one do you want?", true))
        assertNull(quality.beforeFinish("It is 4.", false))
        replies = ArrayDeque(listOf("WRONG - the version is 5"))
        assertTrue("the version is 5" in quality.beforeFinish("It is 4.", true)!!)
        assertNull(quality.beforeFinish("It is 5.", true))
    }

    @Test
    fun `sandbox mode can read research but not change it`() {
        val root = folder.newFolder("box")
        val note = File(base, "n.md").apply { writeText("fact") }
        val files = WorkspaceFiles(null, null, root.path, sandbox = root, readOnly = base)
        assertEquals("fact", files.readText(note.path).getOrThrow())
        assertTrue(files.writeText(note.path, "x").isFailure)
        assertFalse(files.delete(note.path))
        assertTrue(files.readText(folder.newFile("secret").path).isFailure)
    }

    @Test
    fun `folders list folders first and paths stay openable`() {
        val files = workspace.files
        listOf("src/b.py", "src/A.py", "src/sub/x.py", "top.txt").forEach { files.writeText(it, "1").getOrThrow() }
        assertEquals(listOf("src", "top.txt"), files.list("").getOrThrow().map { it.path })
        assertEquals(listOf("src/sub", "src/A.py", "src/b.py"), files.list("src").getOrThrow().map { it.path })
        assertTrue(files.isRoot(files.rootDir!!.path))
        assertFalse(files.isRoot("src"))
    }

    @Test
    fun `a shortened result keeps its place in the chat`() {
        session.addUserMessage("look it up")
        val message = session.addToolResult("", "long ".repeat(500))
        val before = session.promptTokens()
        session.shortenResult(message, "short")
        assertEquals("short", session.getHistory().last().content)
        assertEquals(MessageRole.TOOL, session.getHistory().last().role)
        assertTrue(session.promptTokens() < before)
    }

    @Test
    fun `compression waits while steps are small and comes early before a big one`() {
        val small = CompactionTiming()
        listOf(8000, 8200, 8400).forEach { assertFalse(small.due(it, 10_000)) }
        val big = CompactionTiming()
        listOf(4000, 6000).forEach { assertFalse(big.due(it, 10_000)) }
        assertTrue("another 2000 would not fit", big.due(8_100, 10_000))
        assertFalse(small.nextStep(10_000) > 2_500)
    }

    @Test
    fun `a finished plan step is a good moment once the memory is mostly used`() {
        val timing = CompactionTiming()
        assertFalse(timing.due(5_000, 10_000, done = 1))
        assertTrue(timing.due(7_200, 10_000, done = 2))
        assertFalse(timing.due(7_300, 10_000, done = 2))
    }

    @Test
    fun `slow devices keep less to read again and every round frees about half`() {
        assertEquals(3_500, CompactionTiming { 2_000f }.keep(10_000, 1_000))
        assertEquals(2_000, CompactionTiming { 50f }.keep(10_000, 1_000))
        assertEquals(1_000, CompactionTiming().keep(10_000, 4_000))
        assertEquals(800, CompactionTiming().keep(10_000, 9_000))
    }

    @Test
    fun `a row of failures is called out until something works or changes`() {
        val seen = SeenResults(ToolWorkspace())
        val notes = (1..5).map { seen.check("run_shell_command", "curl $it", "Error: exit code $it") }
        assertEquals(listOf(true, true, true, false, false), notes.map { it == null })
        assertEquals(null, seen.check("run_shell_command", "ls", "a.txt"))
        assertEquals(null, seen.check("run_shell_command", "curl 9", "Error: exit code 9"))
    }

    @Test
    fun `long gathering without a change is called out every fifteen steps`() {
        val pace = StepLimit(ToolWorkspace())
        val called = (1..30).filter { pace.next(); pace.enoughGathered() != null }
        assertEquals(listOf(15, 30), called)
    }
}
