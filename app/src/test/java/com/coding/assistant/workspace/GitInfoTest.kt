package com.coding.assistant.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Repository identity read off a real `.git` directory. This is what the assistant needs to
 * answer "which repo is linked?" — the reported failure was that none of it ever reached
 * the prompt.
 */
class GitInfoTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun repo(config: String? = null, head: String? = null): String {
        val root = tmp.newFolder("proj")
        if (config != null || head != null) {
            File(root, ".git").mkdirs()
            config?.let { File(root, ".git/config").writeText(it) }
            head?.let { File(root, ".git/HEAD").writeText(it) }
        }
        return root.absolutePath
    }

    @Test
    fun `reads https origin and branch`() {
        val root = repo(
            config = """
                [core]
                	repositoryformatversion = 0
                [remote "origin"]
                	url = https://github.com/maxjivi05/VibeCoder.git
                	fetch = +refs/heads/*:refs/remotes/origin/*
            """.trimIndent(),
            head = "ref: refs/heads/main\n",
        )
        assertEquals("https://github.com/maxjivi05/VibeCoder.git", GitInfo.remoteOf(root))
        assertEquals("main", GitInfo.branchOf(root))
        assertTrue(GitInfo.isGitRepo(root))
    }

    @Test
    fun `reads ssh origin`() {
        val root = repo(config = "[remote \"origin\"]\n\turl = git@github.com:maxjivi05/VibeCoder.git\n")
        assertEquals("maxjivi05/VibeCoder", GitInfo.slugOf(GitInfo.remoteOf(root)))
    }

    @Test
    fun `slug parsing handles both url forms and trailing slash`() {
        assertEquals("a-b/c.d", GitInfo.slugOf("https://github.com/a-b/c.d.git"))
        assertEquals("owner/repo", GitInfo.slugOf("https://github.com/owner/repo/"))
        assertEquals("owner/repo", GitInfo.slugOf("git@github.com:owner/repo.git"))
        assertEquals("", GitInfo.slugOf(""))
    }

    @Test
    fun `detached head is reported as such`() {
        val root = repo(head = "9f1c2ab3d4e5f6a7b8c9\n")
        assertTrue(GitInfo.branchOf(root).startsWith("(detached"))
    }

    @Test
    fun `non repo folder yields empties rather than throwing`() {
        val root = repo()
        assertEquals("", GitInfo.remoteOf(root))
        assertEquals("", GitInfo.branchOf(root))
        assertFalse(GitInfo.isGitRepo(root))
    }

    @Test
    fun `repo with no origin remote yields empty remote but keeps branch`() {
        val root = repo(config = "[core]\n\trepositoryformatversion = 0\n", head = "ref: refs/heads/dev\n")
        assertEquals("", GitInfo.remoteOf(root))
        assertEquals("dev", GitInfo.branchOf(root))
    }
}
