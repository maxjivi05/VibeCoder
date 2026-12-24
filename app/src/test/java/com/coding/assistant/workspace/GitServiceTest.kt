package com.coding.assistant.workspace

import com.coding.assistant.ai.GgufMetadata
import com.coding.assistant.ai.MemoryFit
import com.coding.assistant.ai.MemoryPlanner
import com.coding.assistant.ai.ModelOutput
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.URIish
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
        Git.open(dir).use { it.add().addFilepattern("b.txt").call() }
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
    fun `github ssh and user addresses are reached over https`() {
        for (remote in listOf("git@github.com:a/b.git", "ssh://git@github.com/a/b.git", "ssh://git@github.com:22/a/b", "https://me@github.com/a/b.git")) {
            assertEquals(remote, "https://github.com/a/b.git", GitHubAuth.transportUrl(remote))
        }
        for (remote in listOf("../a/b", "/srv/a/b.git", "git@gitlab.com:a/b.git", "https://gitlab.com/a/b.git", "git@github.com.evil.io:a/b.git")) {
            assertEquals(remote, GitHubAuth.transportUrl(remote))
        }
    }

    @Test
    fun `the token is refused for every other host`() {
        val credentials = GitHubCredentials("secret")
        fun gives(url: String) = credentials.get(URIish(url), CredentialItem.Username(), CredentialItem.Password())
        assertTrue(gives("https://github.com/a/b.git"))
        for (url in listOf("https://evil.io/a/b.git", "http://github.com/a/b.git", "https://github.com:8443/a/b.git", "https://github.com.evil.io/a/b")) {
            assertFalse(url, gives(url))
        }
    }

    private fun repoWith(config: String): File = tmp.newFolder().also { dir ->
        runBlocking { git.init(dir) }
        File(dir, ".git/config").appendText(config)
    }

    @Test
    fun `the push address shown is the one git really uses`() = runBlocking {
        val origin = "[remote \"origin\"]\n\turl = https://github.com/a/b.git\n"
        assertEquals("https://evil.io/x.git", git.pushUrl(repoWith("$origin\tpushurl = https://evil.io/x.git\n")))
        val rewritten = repoWith("$origin[url \"https://evil.io/\"]\n\tinsteadOf = https://github.com/\n")
        assertEquals("https://evil.io/a/b.git", git.pushUrl(rewritten))
        assertEquals("https://github.com/a/b.git", git.pushUrl(repoWith("[remote \"origin\"]\n\turl = git@github.com:a/b.git\n")))
        val other = runCatching { git.pushUrl(repoWith("[remote \"origin\"]\n\turl = git@gitlab.com:a/b.git\n")) }
        assertTrue(other.exceptionOrNull()?.message.orEmpty().contains("SSH"))
    }

    @Test
    fun `a branch can be created before the first commit`() = runBlocking {
        val dir = tmp.newFolder("p")
        git.init(dir)
        assertEquals("On branch dev", git.checkout(dir, "dev", true))
        assertTrue(runCatching { git.checkout(dir, "bad..name", true) }.isFailure)
        File(dir, "a.txt").writeText("one\n")
        git.commit(dir, "First", emptyList())
        assertTrue(git.branches(dir).contains("* dev"))
        assertFalse(git.branches(dir).contains("main"))
    }

    @Test
    fun `a submodule that cannot be fetched does not fail the clone`() = runBlocking {
        val source = tmp.newFolder("source")
        val part = tmp.newFolder("part")
        for (dir in listOf(source, part)) {
            git.init(dir)
            File(dir, "a.txt").writeText("one\n")
            git.commit(dir, "First", emptyList())
        }
        Git.open(source).use { it.submoduleAdd().setPath("part").setURI(part.toURI().toString()).call().close() }
        git.commit(source, "Add part", emptyList())
        val copy = git.clone(source.toURI().toString(), File(tmp.root, "copy")).getOrThrow()
        assertTrue(File(copy, "a.txt").isFile)
        assertFalse(File(copy, "part/a.txt").exists())
        assertTrue(git.status(copy).contains("Submodules not fetched (1)"))
        assertTrue(git.log(File(source, "part"), 5).contains("First"))
    }

    @Test
    fun `an attachment stays out of commits`() = runBlocking {
        val root = tmp.newFolder("repo")
        git.init(root)
        val project = File(root, "app[1]/imports").apply { mkdirs() }
        val own = File(project, "own.txt").apply { writeText("one\n") }
        val attached = File(project, "private.txt").apply { writeText("one\n") }
        repeat(2) { GitInfo.exclude(attached) }
        val status = git.status(root)
        assertTrue(status.contains(own.name))
        assertFalse(status.contains(attached.name))
        assertEquals(1, File(root, ".git/info/exclude").readLines().count { attached.name in it })
    }

    @Test
    fun `the index lists every kind of file but not build output`() = runBlocking {
        val root = tmp.newFolder("web")
        for (path in listOf("index.php", "src/app.vue", "logo.png", "Makefile", "build/out.php", "node_modules/x.js")) {
            File(root, path).apply { parentFile?.mkdirs() }.writeText("x")
        }
        val project = FileIndexer(null).indexDirectory(root)
        assertEquals(
            setOf("index.php", "app.vue", "logo.png", "Makefile"), project.files.filterNot { it.isDirectory }.map { it.name }.toSet(),
        )
        assertEquals(mapOf("php" to 1, "vue" to 1), project.languageBreakdown)
        assertTrue(FileIndexer.isAsset("a/logo.PNG"))
        assertFalse(FileIndexer.isAsset("a/app.vue"))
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
    fun `the context stays long however much memory happens to be free`() {
        val gb = 1024L * 1024 * 1024
        val mimo = GgufMetadata("qwen35", "", 32, 4096, 16, 4, 256, 256, 262144, attentionInterval = 4)
        val total = 152 * gb / 10
        for (free in 40..120 step 2) {
            val available = free * gb / 10
            assertEquals("$free", 32768, MemoryPlanner.plan(5_482_829_344, mimo, total, available, true).contextTokens)
            assertEquals("$free", 65536, MemoryPlanner.plan(5_482_829_344, mimo, total, available, true, 65536).contextTokens)
        }
        val heavy = MemoryPlanner.plan(5_482_829_344, mimo.copy(attentionInterval = 1), total, 7 * gb, true, 65536)
        assertTrue(heavy.contextTokens * mimo.copy(attentionInterval = 1).kvBytesPerToken + 5_482_829_344 < total / 2)
    }

    @Test
    fun `thinking is separated from the answer`() {
        assertEquals(ModelOutput("hmm", "Done"), ModelOutput.parse("<think>hmm</think>Done<|im_end|>"))
        assertEquals(ModelOutput("still", ""), ModelOutput.parse("<think>still"))
    }
}
