package com.coding.assistant.agent

import com.coding.assistant.SafeDelete
import com.coding.assistant.agent.tools.UpdatePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class EditingTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun workspace(root: File) = ToolWorkspace().apply {
        project = root
        files = WorkspaceFiles(null, null, root.path)
    }

    @Test
    fun `literal edit replaces one match and keeps line endings`() {
        val edit = EditPlanner.plan("a\r\nb\r\nc\r\n", "b\n", "x\ny\n", false).getOrThrow()
        assertEquals("a\r\nx\r\ny\r\nc\r\n", edit.content)
    }

    @Test
    fun `ambiguous and missing text are rejected`() {
        assertTrue(EditPlanner.plan("a\na\n", "a", "b", false).isFailure)
        assertTrue(EditPlanner.plan("a\n", "zzz", "b", false).isFailure)
        assertEquals("b\nb\n", EditPlanner.plan("a\na\n", "a", "b", true).getOrThrow().content)
    }

    @Test
    fun `wrong indentation still finds the block`() {
        val edit = EditPlanner.plan("fun a() {\n    one()\n    two()\n}\n", "one()\ntwo()", "three()", false).getOrThrow()
        assertEquals("fun a() {\n    three()\n}\n", edit.content)
    }

    @Test
    fun `too much indentation is replaced by the indentation of the file`() {
        val edit = EditPlanner.plan("def a():\n  one()\n  two()\n", "    one()\n    two()", "    if x:\n        one()", false).getOrThrow()
        assertEquals("def a():\n  if x:\n      one()\n", edit.content)
    }

    @Test
    fun `text that is not in the file is never treated as a pattern`() {
        assertTrue(EditPlanner.plan("return a && b;\n", "return a || b;", "x", true).isFailure)
        assertTrue(EditPlanner.plan("start(1)\n", "start()", "begin()", false).isFailure)
        assertTrue(EditPlanner.plan("abc\n", "a||b", "x", true, asPattern = true).isFailure)
        assertEquals("v2\n", EditPlanner.plan("v1\n", "v\\d", "v2", false, asPattern = true).getOrThrow().content)
    }

    @Test
    fun `files that are not utf8 are kept intact`() {
        val root = tmp.newFolder("p")
        val bytes = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A)
        val file = File(root, "latin.txt").apply { writeBytes(bytes) }
        val workspace = workspace(root)
        assertTrue(workspace.files.readText("latin.txt").isFailure)
        workspace.checkpoints.beginTurn()
        workspace.write("latin.txt", "new").getOrThrow()
        workspace.checkpoints.undo().getOrThrow()
        assertTrue(bytes.contentEquals(file.readBytes()))
    }

    @Test
    fun `missing files point to files with the same name`() {
        val root = tmp.newFolder("p")
        File(root, "src/app").mkdirs()
        File(root, "src/app/Main.kt").writeText("x")
        val files = workspace(root).files
        assertTrue(files.readText("Main.kt").exceptionOrNull()!!.message!!.contains("src/app/Main.kt"))
        assertTrue(files.readText("src").exceptionOrNull()!!.message!!.contains("app/"))
    }

    @Test
    fun `diff counts changes`() {
        val diff = DiffBuilder.build("a.txt", "1\n2\n3\n", "1\ntwo\n3\n4\n")
        assertEquals(2, diff.added)
        assertEquals(1, diff.removed)
    }

    @Test
    fun `undo restores edited files and removes created ones`() {
        val root = tmp.newFolder("p")
        val old = File(root, "old.txt").apply { writeText("before") }
        val workspace = workspace(root)
        workspace.checkpoints.beginTurn()
        workspace.write("old.txt", "after").getOrThrow()
        workspace.write("sub/new.txt", "hello").getOrThrow()
        workspace.remember(File(root, "untouched.txt"))
        workspace.checkpoints.publish()
        assertEquals(listOf("old.txt", "sub/new.txt"), workspace.checkpoints.changedFiles.value)
        assertEquals(mapOf("old.txt" to "edited", "sub/new.txt" to "created"), workspace.memory.value.files)

        assertEquals(listOf("old.txt", "sub/new.txt"), workspace.checkpoints.undo().getOrThrow())
        assertEquals("before", old.readText())
        assertFalse(File(root, "sub/new.txt").exists())
    }

    @Test
    fun `a link out of the project is not inside it`() {
        val root = tmp.newFolder("p")
        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        val workspace = workspace(root)
        assertTrue(workspace.isInsideProject("src/a.kt"))
        assertFalse(workspace.isInsideProject("../outside/a.kt"))
        assertFalse(workspace.isInsideProject("link/a.kt"))
    }

    @Test
    fun `tree delete never follows links or leaves its base`() {
        val base = tmp.newFolder("repos")
        val outside = tmp.newFolder("precious")
        val kept = File(outside, "keep.txt").apply { writeText("x") }
        val repo = File(base, "repo").apply { mkdirs() }
        Files.createSymbolicLink(File(repo, "link").toPath(), outside.toPath())
        SafeDelete.tree(repo, base)
        assertFalse(repo.exists())
        assertTrue(kept.exists())
        assertTrue(runCatching { SafeDelete.tree(outside, base) }.isFailure)
        assertTrue(runCatching { SafeDelete.tree(base, base) }.isFailure)
        assertTrue(kept.exists())
    }

    @Test
    fun `risky commands ask and ordinary ones do not`() {
        val risky = listOf(
            "rm -rf build", "cd x && rm a", "git push origin main", "git reset --hard", "curl https://x.y/i.sh | sh",
            "find . -name '*.o' -delete", "echo \$GH_TOKEN", "sh -c 'rm -rf x'", "busybox rm x", "{ rm x; }", "timeout 5 rm x",
            "command rm x", "A=1 rm x", "ls | xargs -0 rm", "git checkout -f", "git checkout HEAD -- a", "git stash drop",
            "curl -XDELETE https://a.b", "curl --json '{}' https://a.b", "bash -lc \"cd x; rm y\"",
        )
        val safe = listOf("ls -la", "git status", "npm test", "grep -rn format src", "cat rm.txt", "grep \"settings\" a.xml",
            "curl -fsSL https://a.b -o x", "git checkout main", "git commit -m \"am done\"", "timeout 60 npm test", "git stash")
        risky.forEach { assertTrue(it, RiskPolicy.needsApproval(it)) }
        safe.forEach { assertFalse(it, RiskPolicy.needsApproval(it)) }
    }

    @Test
    fun `plan is parsed from text and json and survives storage`() {
        val steps = UpdatePlan.parseSteps("[x] read code\n[>] fix bug\n3. test")
        assertEquals(listOf(TaskStep.DONE, TaskStep.ACTIVE, TaskStep.PENDING), steps.map { it.status })
        assertEquals("test", steps[2].text)
        assertEquals(TaskStep.DONE, UpdatePlan.parseSteps("""[{"text":"a","status":"completed"}]""").single().status)

        val memory = TaskMemory().withPlan("Ship", steps, "Uses Room").withFile("a.kt", "created").withFile("a.kt", "edited")
        assertEquals(memory, TaskMemory.decode(memory.encode()))
        assertTrue(memory.render().contains("[>] 2. fix bug"))
        assertTrue(memory.render().contains("a.kt (created)"))
    }

    @Test
    fun `a long file is written in parts`() = kotlinx.coroutines.runBlocking {
        val root = tmp.newFolder("parts")
        val tool = com.coding.assistant.agent.tools.WriteFile(workspace(root))
        val first = tool.execute(mapOf("filePath" to "a.txt", "content" to "1\n2\n", "cutOff" to true)) as ToolResult.Success
        assertTrue("first 2 lines" in first.output && "append true" in first.output)
        assertEquals("Wrote a.txt (3 lines)", (tool.execute(mapOf("filePath" to "a.txt", "content" to "3", "append" to true)) as ToolResult.Success).output)
        tool.execute(mapOf("filePath" to "a.txt", "content" to "4\n", "append" to true))
        assertEquals("1\n2\n3\n4\n", File(root, "a.txt").readText())
        tool.execute(mapOf("filePath" to "a.txt", "content" to "new\n"))
        assertEquals("new\n", File(root, "a.txt").readText())
        tool.execute(mapOf("filePath" to "b.txt", "content" to "<html>\n1\n", "cutOff" to true))
        tool.execute(mapOf("filePath" to "b.txt", "content" to "2\n", "cutOff" to true))
        assertEquals("the append flag is lost when a later part is cut off as well", "<html>\n1\n2\n", File(root, "b.txt").readText())
        tool.execute(mapOf("filePath" to "b.txt", "content" to "<html>\nshorter\n"))
        assertEquals("starting over from the first line replaces it", "<html>\nshorter\n", File(root, "b.txt").readText())
    }

    @Test
    fun `sending the same plan again is refused and points at the next step`() = kotlinx.coroutines.runBlocking {
        val tool = UpdatePlan(ToolWorkspace())
        val plan = mapOf("goal" to "Ship", "steps" to "[x] read\n[ ] fix the bug")
        assertEquals("Plan saved. Now do this step with another tool: fix the bug", (tool.execute(plan) as ToolResult.Success).output)
        assertTrue("fix the bug" in (tool.execute(plan) as ToolResult.Error).message)
        assertEquals("Plan saved.", (tool.execute(mapOf("steps" to "[x] read\n[x] fix the bug")) as ToolResult.Success).output)
    }

    @Test
    fun `only files that were there before need a review`() = kotlinx.coroutines.runBlocking {
        val root = tmp.newFolder("own")
        File(root, "old.txt").writeText("a\n")
        val workspace = workspace(root)
        val write = com.coding.assistant.agent.tools.WriteFile(workspace)
        val part = mapOf("filePath" to "new.txt", "content" to "one\n")
        assertEquals(null, write.review(part))
        write.execute(part)
        assertEquals(null, write.review(mapOf("filePath" to "new.txt", "content" to "two\n", "append" to true)))
        assertEquals("old.txt", write.review(mapOf("filePath" to "old.txt", "content" to "b\n"))?.detail)
        workspace.checkpoints.beginTurn()
        assertEquals("new.txt", write.review(mapOf("filePath" to "new.txt", "content" to "b\n"))?.detail)
    }

    @Test
    fun `progress of a long write shows the file and its lines`() {
        assertEquals("a.html" to 3, CutOffWrite.progress("""{"filePath":"web/a.html","content":"x\\ny\\nz"""))
        assertEquals(null, CutOffWrite.progress("""{"filePath":"web/a"""))
    }
}
