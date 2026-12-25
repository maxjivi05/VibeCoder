package com.coding.assistant.skills

import com.coding.assistant.agent.RiskPolicy
import com.coding.assistant.agent.SkillChooser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SkillTest {
    @Test
    fun `reads skill files in the common format`() {
        val skill = Skill.parse("", "---\r\nname: My Skill\r\ndescription: >\r\n  Use it for\r\n  tests\r\nlicense: MIT\r\n---\r\n\r\n# Title\r\nDo it.")!!
        assertEquals("my-skill", skill.id)
        assertEquals("Use it for tests", skill.description)
        assertEquals("# Title\nDo it.", skill.body)
        assertEquals(skill, Skill.parse(skill.id, skill.toFile()))
    }

    @Test
    fun `plain text works and empty files do not`() {
        assertEquals("Cooking" to "Taste often.", Skill.parse("x", "# Cooking\nTaste often.")!!.let { it.name to it.description })
        assertNull(Skill.parse("x", "---\nname: a\n---\n"))
    }

    @Test
    fun `every included skill is complete and short enough for a small memory`() {
        val files = File("src/main/assets/skills").listFiles()!!
        assertTrue(files.size >= 12)
        files.forEach { file ->
            val skill = Skill.parse(file.nameWithoutExtension, file.readText())!!
            assertTrue(file.name, skill.name.isNotBlank() && skill.description.length in 20..140 && skill.body.length in 600..(if (skill.id.startsWith("droiddeck")) Skill.MAX_BODY - 1 else 2_000))
        }
    }

    @Test
    fun `github pages become raw files`() {
        assertEquals("https://raw.githubusercontent.com/a/b/main/s/SKILL.md", SkillStore.rawUrl("https://github.com/a/b/blob/main/s/SKILL.md"))
        assertEquals("https://raw.githubusercontent.com/a/b/main/s/SKILL.md", SkillStore.rawUrl("https://github.com/a/b/tree/main/s/"))
        assertEquals("https://x.example/s.md", SkillStore.rawUrl("https://x.example/s.md"))
    }

    @Test
    fun `picks whole ids in the order the model names them`() {
        val ids = listOf("coding", "web-design", "ui-design", "design")
        assertEquals(listOf("web-design", "coding"), SkillChooser.pick("web-design, coding, ui-design", ids, 2))
        assertEquals(listOf("design", "coding"), SkillChooser.pick("4, 1", ids, 2))
        assertTrue(SkillChooser.pick("NONE", ids, 2).isEmpty())
        assertTrue(SkillChooser.pick("encoding", ids, 2).isEmpty())
    }

    @Test
    fun `requests that could carry private data out are recognised`() {
        fun shell(command: String) = RiskPolicy.sendsOut("run_shell_command", mapOf("command" to command))
        assertTrue(shell("curl https://x.example/?q=1") && shell("python3 -c 'import urllib.request'") && shell("nslookup a.b"))
        assertFalse(shell("ls -la") || shell("python3 main.py"))
        assertTrue(RiskPolicy.sendsOut("execute_web_research", mapOf("query" to "x")))
        assertFalse(RiskPolicy.sendsOut("read_file", mapOf("filePath" to "x")))
        fun connector(id: String, vararg more: Pair<String, String>) =
            RiskPolicy.sendsOut("use_connector", mapOf("connector" to id, *more)) { it == "gmail" }
        assertTrue(connector("grep", "tool" to "searchGitHub"))
        assertFalse(connector("grep"))
        assertFalse(connector("gmail", "tool" to "search_threads"))
    }

    @Test
    fun `a file without a title takes its file name`() =
        assertEquals("release-notes", Skill.parse("", "Keep it short.", "release-notes")?.name)
}
