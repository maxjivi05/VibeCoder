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
