package com.coding.assistant.workspace

import com.coding.assistant.ai.GgufMetadata
import com.coding.assistant.ai.MemoryFit
import com.coding.assistant.ai.MemoryPlanner
import com.coding.assistant.ai.ModelOutput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitServiceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val git = GitService { "secret" }

    @Test
    fun `init commit log and diff`() = runBlocking {
        val dir = tmp.newFolder("p")
        git.init(dir)
        File(dir, "a.txt").writeText("one\n")
        assertTrue(git.status(dir).contains("a.txt"))
        git.commit(dir, "First", emptyList())
        assertTrue(git.log(dir, 5).contains("First"))
        File(dir, "a.txt").writeText("two\n")
        assertTrue(git.diff(dir, null, false).contains("+two"))
        git.checkout(dir, "dev", true)
        assertTrue(git.branches(dir).contains("dev"))
        assertFalse(git.redact("x secret y").contains("secret"))
    }

    @Test
    fun `paths and commits stay inside a project that is part of a larger repository`() = runBlocking {
        val root = tmp.newFolder("repo")
        git.init(root)
        val project = File(root, "app").apply { mkdirs() }
        val inside = File(project, "a.txt").apply { writeText("one\n") }
        val outside = File(root, "b.txt").apply { writeText("one\n") }
        git.commit(root, "First", emptyList())
        inside.writeText("two\n")
        outside.writeText("two\n")
        for (path in listOf("a.txt", "./a.txt", inside.path, "app/a.txt")) {
            assertTrue(path, git.diff(project, path, false).contains("+two"))
        }
        assertFalse(git.diff(project, null, false).contains("b.txt"))
        assertTrue(git.commit(project, "Second", emptyList()).startsWith("Committed"))
        assertTrue(git.status(root).contains("b.txt"))
        assertFalse(git.status(root).contains("a.txt"))
        assertTrue(runCatching { git.diff(project, "../../x", false) }.isFailure)
    }

    @Test
    fun `a commit of one path leaves other staged files alone`() = runBlocking {
        val dir = tmp.newFolder("p")
        git.init(dir)
        listOf("a.txt", "b.txt", "c.txt").forEach { File(dir, it).writeText("one\n") }
        git.commit(dir, "First", emptyList())
        File(dir, "a.txt").writeText("two\n")
        File(dir, "b.txt").writeText("two\n")
        org.eclipse.jgit.api.Git.open(dir).use { it.add().addFilepattern("b.txt").call() }
        assertTrue(git.commit(dir, "Only a", listOf("a.txt")).startsWith("Committed"))
        assertTrue(git.status(dir).contains("Staged (1)"))
        File(dir, "c.txt").delete()
        assertTrue(git.commit(dir, "Drop c", listOf("c.txt")).startsWith("Committed"))
        assertTrue(git.status(dir).contains("Staged (1)"))
    }

    @Test
    fun `tokens only go to github over https`() {
        assertTrue(GitHubAuth.isGitHub("https://github.com/a/b"))
        for (url in listOf("http://github.com/a/b", "https://github.com.evil.io/a", "https://x@github.com/a", "https://evil.io/github.com")) {
            assertFalse(url, GitHubAuth.isGitHub(url))
        }
    }

    @Test
    fun `repository input forms`() {
        for (input in listOf("a/b", "github.com/a/b", "https://github.com/a/b/tree/main", "git@github.com:a/b.git")) {
            assertEquals("https://github.com/a/b.git", GitHubAuth.normalizeRepoUrl(input))
        }
        assertNull(GitHubAuth.normalizeRepoUrl("file:///etc"))
    }

    @Test
    fun `document ids map to paths`() {
        assertEquals("/sdcard/Code/x", StoragePaths.fromDocumentId("primary:Code/x", "/sdcard"))
        assertEquals("/storage/1A2B-3C4D/p", StoragePaths.fromDocumentId("1A2B-3C4D:p", "/sdcard"))
        assertNull(StoragePaths.fromDocumentId("bad", "/sdcard"))
    }

    @Test
    fun `memory plan pages big models and honours the limit`() {
        val gb = 1024L * 1024 * 1024
        val small = MemoryPlanner.plan(2 * gb, null, 16 * gb, 12 * gb, true)
        assertEquals(MemoryFit.COMFORTABLE, small.fit)
        assertTrue(small.allowNpu && small.contextTokens >= 8192)
        val large = MemoryPlanner.plan(11 * gb, null, 16 * gb, 9 * gb, true)
        assertEquals(MemoryFit.PAGED, large.fit)
        assertFalse(large.allowNpu)
        assertEquals(MemoryFit.TOO_LARGE, MemoryPlanner.plan(20 * gb, null, 16 * gb, 9 * gb, true).fit)
        assertEquals(4096, MemoryPlanner.plan(2 * gb, null, 16 * gb, 12 * gb, true, 4096).contextTokens)
    }

    @Test
    fun `a tight model still uses the npu and a bigger one shares it`() {
        val gb = 1024L * 1024 * 1024
        val meta = GgufMetadata("qwen35", "", 32, 4096, 32, 8, 0, 0, 262144)
        val tight = MemoryPlanner.plan(5 * gb, meta, 12 * gb, 5 * gb, true)
        assertEquals(MemoryFit.TIGHT, tight.fit)
        assertEquals(MemoryPlanner.ALL_LAYERS, tight.npuLayers)
        assertTrue(tight.contextTokens >= 4096)
        assertEquals(MemoryFit.PAGED, MemoryPlanner.plan(5 * gb, meta, 12 * gb, 5 * gb, false).fit)
        val hybrid = meta.copy(attentionInterval = 4)
        assertEquals(meta.kvBytesPerToken / 4, hybrid.kvBytesPerToken)
        val long = MemoryPlanner.plan(5 * gb, hybrid, 15 * gb, 5 * gb, true)
        assertEquals(MemoryFit.TIGHT, long.fit)
        assertEquals(32768, long.contextTokens)
        assertEquals(8192, MemoryPlanner.plan(5 * gb, hybrid, 15 * gb, 5 * gb, true, 8192).contextTokens)
        assertTrue(MemoryPlanner.plan(5 * gb, hybrid, 15 * gb, 12 * gb, false).contextTokens <= 16384)
        val shared = MemoryPlanner.plan(10 * gb, meta, 12 * gb, 5 * gb, true)
        assertEquals(MemoryFit.PAGED, shared.fit)
        assertTrue(shared.npuLayers in 8..31)
    }

    @Test
    fun `thinking is separated from the answer`() {
        assertEquals(ModelOutput("hmm", "Done"), ModelOutput.parse("<think>hmm</think>Done<|im_end|>"))
        assertEquals(ModelOutput("still", ""), ModelOutput.parse("<think>still"))
    }
}
