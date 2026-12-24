package com.coding.assistant.agent

import com.coding.assistant.agent.tools.CreateMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TaskMemoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun media(path: String) = TaskStep(path, kind = TaskKind.MEDIA, media = MediaRequest(MediaKind.IMAGE, "a cat", path))
    private val check = TaskStep("check", kind = TaskKind.CHECK)

    @Test
    fun `tasks stay in working order whatever order they arrive in`() {
        val memory = TaskMemory().with(check).with(media("a.png")).with(TaskStep("Commit", kind = TaskKind.USER))
            .with(TaskStep("web", kind = TaskKind.RESEARCH)).withPlan("Site", listOf(TaskStep("Write page"), TaskStep("Style it")), null)
        assertEquals(
            listOf(TaskKind.RESEARCH, TaskKind.WORK, TaskKind.WORK, TaskKind.USER, TaskKind.MEDIA, TaskKind.CHECK), memory.steps.map { it.kind },
        )
        assertEquals(memory, TaskMemory.decode(memory.encode()))
    }

    @Test
    fun `a new plan cannot drop tasks the user or the app added`() {
        val memory = TaskMemory().with(TaskStep("Commit", kind = TaskKind.USER)).with(media("a.png")).with(check)
            .withPlan(null, listOf(TaskStep("Write page")), null).withPlan(null, listOf(TaskStep("Other"), TaskStep("commit", TaskStep.DONE)), null)
        assertEquals(listOf("Other", "Commit", "a.png", "check"), memory.steps.map { it.text })
        assertFalse(memory.steps.first { it.kind == TaskKind.USER }.open)
    }

    @Test
    fun `finished tasks clear on the next request and waiting files stay`() {
        val memory = TaskMemory().withPlan("Site", listOf(TaskStep("Write page", TaskStep.DONE)), null).with(media("a.png")).with(check)
        assertEquals(listOf("a.png"), memory.beginTurn().steps.map { it.text })
        assertEquals("", memory.beginTurn().goal)
        val open = TaskMemory().withPlan("Site", listOf(TaskStep("One", TaskStep.DONE), TaskStep("Two")), null)
        assertEquals(open, open.beginTurn())
    }

    @Test
    fun `removing the quality check keeps it off and adding it turns it on`() {
        assertTrue(TaskMemory().checks(true))
        assertFalse(TaskMemory().with(check).without(check).checks(true))
        assertTrue(TaskMemory(check = true).checks(false))
        assertTrue(TaskMemory().with(check).without(TaskKind.CHECK).checks(true))
    }

    @Test
    fun `the model queues a file and the right name and size are kept`() = runBlocking {
        val root = folder.newFolder("project")
        val workspace = ToolWorkspace().apply { files = WorkspaceFiles(null, null, root.path); project = root }
        val tool = CreateMedia(workspace) { listOf(MediaKind.IMAGE, MediaKind.EFFECT) }
        val result = tool.execute(mapOf("kind" to "picture", "prompt" to "a red fox", "filePath" to "assets/fox.jpg", "width" to "800", "height" to "400"))
        assertTrue(result.toString(), result is ToolResult.Success && "assets/fox.png" in result.toString())
        assertEquals(MediaRequest(MediaKind.IMAGE, "a red fox", "assets/fox.png", 800, 400), workspace.memory.value.openMedia.single().media)
        assertTrue(tool.execute(mapOf("kind" to "video", "prompt" to "x", "filePath" to "a.mp4")) is ToolResult.Error)
        assertTrue(tool.execute(mapOf("kind" to "image", "prompt" to "x", "filePath" to "../../a.png")) is ToolResult.Error)
        assertTrue("assets/fox.png" in workspace.memory.value.render())
        assertFalse(CreateMedia(workspace) { emptyList() }.available)
    }
}
