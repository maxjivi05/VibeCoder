package com.coding.assistant.agent

import com.coding.assistant.agent.tools.ReadFile
import com.coding.assistant.agent.tools.UpdatePlan
import kotlinx.coroutines.runBlocking
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.ModelReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StepLimitTest {
    @get:Rule val folder = TemporaryFolder()
    private val workspace = ToolWorkspace()

    private fun plan(steps: String) = runBlocking { UpdatePlan(workspace).execute(mapOf("steps" to steps)) }

    private fun count(onStep: (Int) -> Unit = {}): Int {
        val limit = StepLimit(workspace)
        while (limit.next()) onStep(limit.taken)
        return limit.taken
    }

    @Test
    fun `work that gets nowhere stops at the first limit`() = assertEquals(40, count())

    @Test
    fun `work that moves on may take longer but not forever`() {
        assertEquals(60, count { if (it == 30) workspace.advance() })
        assertEquals(120, count { workspace.advance() })
    }

    @Test
    fun `finishing a plan step counts as progress and editing the plan does not`() {
        plan("[ ] a\n[ ] b")
        val before = workspace.progress
        plan("[>] a\n[ ] b")
        assertEquals(before, workspace.progress)
        plan("[x] a\n[ ] b")
        assertEquals(before + 1, workspace.progress)
    }

    @Test
    fun `an answer with open plan steps is sent back once`() {
        val limit = StepLimit(workspace)
        assertNull(limit.reasonToGoOn("done", false))
        plan("[x] a\n[ ] write tests")
        assertNull("a question goes to the user", limit.reasonToGoOn("Which one do you want?", false))
        assertTrue("write tests" in limit.reasonToGoOn("done", false)!!)
        assertNull(limit.reasonToGoOn("done", false))
    }

    @Test
    fun `a plan left from an earlier request is ignored`() {
        plan("[ ] old step")
        assertNull(StepLimit(workspace).reasonToGoOn("You're welcome", false))
    }

    @Test
    fun `a reply that was cut off is not taken as the answer`() {
        val limit = StepLimit(workspace)
        assertNotNull(limit.reasonToGoOn("half", true))
        assertNotNull(limit.reasonToGoOn("half", true))
        assertNull(limit.reasonToGoOn("half", true))
    }

    @Test
    fun `the same long output is noticed even when the command was worded differently`() {
        val seen = SeenResults(workspace)
        val output = "Traceback (most recent call last): ".repeat(5)
        assertNull(seen.check("shell", "a | head -5", output))
        assertNotNull(seen.check("shell", "a | head -6", output))
        assertNull("another tool", seen.check("read_file", "a", output))
        assertNull(seen.check("shell", "mkdir a", "(finished with no output)"))
        assertNull(seen.check("shell", "mkdir b", "(finished with no output)"))
        assertNotNull(seen.check("shell", "mkdir b", "(finished with no output)"))
        workspace.advance()
        assertNull("a file changed, so running it again makes sense", seen.check("shell", "a | head -5", output))
        assertNotNull(seen.check("shell", "a | head -5", output))
    }

    @Test
    fun `reading file after file again without using them is refused once`() {
        val guard = RereadGuard(workspace)
        fun read(path: String, vararg more: Pair<String, Any>) =
            guard.refusal(ToolRegistry.Call(ReadFile(workspace), mapOf<String, Any>("filePath" to path) + more))
        listOf("a", "b", "c", "a").forEach { assertNull(read(it)) }
        guard.afterCompression()
        assertNull("the first one may be needed", read("a"))
        assertNull("a file not seen yet", read("new"))
        assertNull("a part of a file", read("b", "startLine" to 5))
        assertTrue("a again" in read("./b")!!)
        assertNull("asked twice", read("b"))
        assertNotNull(read("c"))
        workspace.advance()
        assertNull("b was used", read("a"))
    }

    @Test
    fun `files next to the ones read are listed as missing`() {
        val src = folder.newFolder("src")
        listOf("a.js", "b.js", "c.js", "made.js", "d.png").forEach { src.resolve(it).writeText("x") }
        src.resolve("empty.js").writeText("")
        workspace.files = WorkspaceFiles(null, null, folder.root.path)
        workspace.write("src/made.js", "y").getOrThrow()
        assertEquals(listOf("src/c.js"), workspace.unreadBeside(listOf("src/a.js", "src/b.js")))
        assertEquals("one file is not a pattern", emptyList<String>(), workspace.unreadBeside(listOf("src/a.js")))
    }

    @Test
    fun `only real changes count as progress`() {
        workspace.files = WorkspaceFiles(null, null, folder.root.path)
        workspace.write("a.txt", "one").getOrThrow()
        assertEquals(1, workspace.progress)
        workspace.write("a.txt", "one").getOrThrow()
        assertEquals(1, workspace.progress)
        workspace.write("a.txt", "two").getOrThrow()
        assertEquals(2, workspace.progress)
        workspace.project = folder.root
        workspace.write("a.txt", "three").getOrThrow()
        assertEquals(3, workspace.progress)
        val outside = File.createTempFile("scratch", ".py").apply { deleteOnExit() }
        workspace.write(outside.path, "print(1)").getOrThrow()
        assertEquals("a throwaway script is not progress", 3, workspace.progress)
    }

    @Test
    fun `a stuck task gets two chances before it ends`() {
        val limit = StepLimit(workspace)
        assertNotNull(limit.wayOut())
        assertNotNull(limit.wayOut())
        assertNull(limit.wayOut())
    }

    @Test
    fun `an edit that was already made says so`() {
        val again = EditPlanner.plan("total = price * count", "total = price", "total = price * count", false)
        assertTrue(again.isSuccess)
        val done = EditPlanner.plan("total = price * count", "total = amount", "total = price * count", false)
        assertTrue("already is" in done.exceptionOrNull()!!.message!!)
    }

    @Test
    fun `a long file comes with an outline of the rest and fits the limit`() {
        val text = (1..300).joinToString("\n") { "def step_$it(value):\n    return value + $it  # " + "x".repeat(20) }
        folder.newFile("long.py").writeText(text)
        folder.newFile("short.py").writeText("def one():\n    return 1")
        workspace.files = WorkspaceFiles(null, null, folder.root.path)
        workspace.resultLimit = 6_000
        fun read(args: ToolArgs) = (runBlocking { ReadFile(workspace).execute(args) } as ToolResult.Success).output

        val first = read(mapOf("filePath" to "long.py"))
        assertTrue(first.length <= 6_000)
        val next = Regex("continue with startLine (\\d+)").find(first)!!.groupValues[1].toInt()
        val (line, name) = Regex("\n(\\d+): def (step_\\d+)").find(first.substringAfter("Defined further down"))!!.destructured
        assertTrue(line.toInt() >= next)
        assertTrue("def $name(" in read(mapOf("filePath" to "long.py", "startLine" to line.toInt(), "lineCount" to 1)))
        assertFalse("Defined further down" in read(mapOf("filePath" to "short.py")))
        assertFalse("Defined further down" in read(mapOf("filePath" to "long.py", "lineCount" to 5)))
    }

    @Test
    fun `reading a log ends in an answer`() {
        val pace = StepLimit(ToolWorkspace(), StepLimit.LOG_READS)
        val said = (1..7).map { pace.next(); (pace.enoughGathered() != null) to pace.mustAnswer }
        assertEquals(4, said.indexOfFirst { it.first } + 1)
        assertEquals(7, said.indexOfFirst { it.second } + 1)
        val usual = StepLimit(ToolWorkspace())
        repeat(30) { usual.next() }
        assertFalse(usual.mustAnswer)
    }

    @Test
    fun `an empty forced answer stays empty`() {
        val empty = LlamaEngine.GenerationResult("", reply = ModelReply("", ""))
        assertEquals("", StepLimit.withStart(empty, StepLimit.ANSWER_START).reply?.content)
        val answered = StepLimit.withStart(LlamaEngine.GenerationResult("Cause:** old", reply = ModelReply("Cause:** old", "")), StepLimit.ANSWER_START)
        assertEquals("**Cause:** old", answered.reply?.content)
        assertEquals("**Cause:** old", answered.text)
    }
}
