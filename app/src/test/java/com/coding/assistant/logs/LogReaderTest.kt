package com.coding.assistant.logs

import com.coding.assistant.skills.Skill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LogReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val set = File("../skill-sets/droiddeck")
    private val pack = LogPack.parse(File(set, "logs.json").readText())
    private val reader = LogReader { listOf(pack) }

    private fun session(vararg lines: String) = File(folder.newFolder(), "session.log").apply {
        writeText((listOf("== droiddeck-session 0.9.0 mode=steam", "== vulkan driver: turnip") + lines).joinToString("\n"))
    }

    @Test
    fun `a known problem is found with its line, meaning and fix`() {
        val review = reader.review("session.log", session("ok", "gamescope: failed to find physical device"), 8_000)
        assertEquals("DroidDeck", review.pack?.name)
        assertTrue(review.text, "session.log:4" in review.text && "means:" in review.text && "fix:" in review.text)
        assertTrue("Session script started" in review.text)
        assertEquals(listOf("droiddeck", "droiddeck-issues"), reader.skillsFor("Review this.\n${review.text}"))
    }

    @Test
    fun `a problem deep inside a long log is found and colour codes do not hide it`() {
        val filler = Array(30_000) { "== heartbeat $it" }
        val review = reader.review("session.log", session(*filler, "\u001B[31m== steam exited rc=\u001B[0m137", *filler), 6_000)
        assertTrue("session.log:30003" in review.text)
        assertTrue("${review.text.length}", review.text.length <= 6_400)
    }

    @Test
    fun `a healthy session reports no fatal problem`() {
        val text = reader.review("session.log", session("== focused app: 769", "== steam: the app asked for a clean exit", "== steam exited rc=0"), 8_000).text
        assertFalse(text, "[fatal" in text)
    }

    @Test
    fun `the verdict names the cause and how the session ended`() {
        fun verdict(vararg lines: String) = reader.review("session.log", session(*lines), 8_000).text.substringAfter("VERDICT").substringBefore("KNOWN PROBLEMS")
        verdict("== focused app: 769").let { assertTrue(it, "None of the known problems" in it && "still running" in it) }
        verdict("failed to find physical device", "== steam exited rc=0").let { assertTrue(it, "Serious, stopped something" in it && "session.log:3" in it && "about Steam only" in it) }
        assertTrue("was killed" in verdict("This session's process ended without running its own teardown - killed by"))
    }

    @Test
    fun `the guides load for DroidDeck and a general one for other logs`() {
        assertEquals(pack.skills, reader.skillsFor("my game crashes in DroidDeck, why?"))
        assertEquals(listOf("droiddeck"), reader.skillsFor("Write a short page about DroidDeck"))
        assertTrue(reader.skillsFor("Fix the login form").isEmpty())
        val other = session().apply { writeText((1..9).joinToString("\n") { "2026-01-01 10:00:0$it ERROR disk failed" }) }
        val review = reader.review("server.log", other, 5_000)
        assertNull(review.pack)
        assertEquals(listOf(LogReader.GENERAL), reader.skillsFor(review.text))
        (pack.skills + LogReader.GENERAL).forEach { id ->
            val text = listOf(File(set, "skills/$id.md"), File("src/main/assets/skills/$id.md")).first { it.isFile }.readText()
            assertTrue(id, Skill.parse(id, text)!!.body.length in 500 until Skill.MAX_BODY)
        }
    }

    @Test
    fun `logs are told apart from code and prose`() {
        assertTrue(reader.looksLikeLog("x.txt", (1..6).map { "01-02 03:04:05.678  1000  1000 E Tag: broken" }))
        assertFalse(reader.looksLikeLog("Main.kt", listOf("package com.droiddeck.launcher") + List(9) { "val a = 1" }))
        assertFalse(reader.looksLikeLog("", List(9) { "Please make the page blue and add a button." }))
        assertNotNull(reader.reviewPasted((1..9).joinToString("\n") { "12:00:0$it err:module:import_dll Library X.dll not found" }, 4_000, folder.root))
        assertNull(reader.reviewPasted("make an audio file that says hello", 4_000, folder.root))
    }

    @Test
    fun `a shared zip is unpacked without leaving its folder`() {
        val zip = folder.newFile("DroidDeck-1.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (name in listOf("a/session.log", "../escape.log", "lib.so")) { out.putNextEntry(ZipEntry(name)); out.write("== steam exited rc=137\n".toByteArray()); out.closeEntry() }
        }
        val into = File(folder.root, "out")
        assertTrue(LogArchive.isZip(zip) && LogArchive.hasLogs(zip))
        LogArchive.unpack(zip, into)
        assertEquals(listOf("a/session.log"), LogArchive.logs(into).map { it.relativeTo(into).path })
        assertFalse(File(folder.root, "escape.log").exists())
        assertTrue("session.log:1" in reader.review("DroidDeck-1.zip", into, 5_000).text)
    }

    @Test
    fun `every sign has a rule that compiles and a safe shortcut`() {
        assertEquals(pack.signs.size, pack.signs.map { it.id }.distinct().size)
        pack.signRules.size + pack.milestoneRules.size
        assertEquals("steam exited rc=", LineRule.anchorOf("""steam exited rc=(?:1|2)\b"""))
        assertEquals("", LineRule.anchorOf("lost device|device lost"))
        assertTrue(LineRule("a[(]bc defgh").matches("A(bc defgh", "a(bc defgh"))
    }

    private fun folder(name: String, files: Map<String, String>): java.io.File {
        val root = folder.newFolder(name)
        files.forEach { (path, text) -> java.io.File(root, path).apply { parentFile!!.mkdirs(); writeText(text) } }
        return root
    }

    private val header = "== droiddeck-session Tue Oct 20 20:55:29 EDT 2026 mode=steam"

    @Test
    fun `lines from earlier sessions are not blamed`() {
        val old = "[2026-10-18 10:00:00] GameAction [AppID 5, ActionID 1] : LaunchApp changed task to Failed with \"\"\nundated line of that time, Too many open files"
        val now = "[2026-10-20 20:56:00] GameAction [AppID 5, ActionID 2] : LaunchApp changed task to Failed with \"\""
        val before = reader.review("DroidDeck-a.zip", folder("a", mapOf("session.log" to header, "steam/console_log.txt" to old)), 8_000).text
        assertTrue(before, "Steam gave up" !in before && "file handles" !in before)
        val current = reader.review("DroidDeck-b.zip", folder("b", mapOf("session.log" to header, "steam/console_log.txt" to "$old\n$now")), 8_000).text
        assertTrue(current, "Steam gave up" in current)
        val solved = "$now\n[2026-10-20 20:57:00] GameAction [AppID 5, ActionID 3] : LaunchApp changed task to Completed with \"\""
        assertTrue("Steam gave up" !in reader.review("DroidDeck-c.zip", folder("c", mapOf("session.log" to header, "steam/console_log.txt" to solved)), 8_000).text)
    }

    @Test
    fun `the newest session of a zip is reviewed`() {
        val text = reader.review("DroidDeck-d.zip", folder("d", mapOf(
            "2026-10-19-01-steam/session.log" to "== droiddeck-session Mon Oct 19 20:55:29 EDT 2026 mode=steam\nfailed to find physical device",
            "2026-10-20-01-steam/session.log" to header,
        )), 8_000).text
        assertTrue(text, "covers the newest, 2026-10-20-01-steam" in text && "no usable Vulkan driver" !in text)
    }

    @Test
    fun `game starts tell how long a game ran and whether it was seen`() {
        val console = """
            [2026-10-20 20:56:00] Game process added : AppID 77 "/root/reaper SteamLaunch AppId=77 -- '/root/.local/share/Steam/steamapps/common/Proton 11/proton' '/root/.local/share/Steam/steamapps/common/Slow Racer/racer.exe'"
            [2026-10-20 20:56:01] Game process added : AppID 77 "child"
            [2026-10-20 20:56:20] Game process removed: AppID 77 "child"
            [2026-10-20 20:56:45] Game process removed: AppID 77 "/root/reaper"
            [2026-10-20 20:57:00] GameAction [AppID 88, ActionID 1] : LaunchApp waiting for user response to ShowInterstitials ""
        """.trimIndent()
        val session = "$header\ndroiddeck-proton: components: checked 4 file(s) in DroidDeck-Proton 11 for app 77\n== focused app: 77 (touch mode unset)"
        val text = reader.review("DroidDeck-e.zip", folder("e", mapOf("session.log" to session, "steam/console_log.txt" to console)), 8_000).text
        assertTrue(text, "- Slow Racer (77) with DroidDeck-Proton 11: it ran 45 seconds, then ended; its window came to the front" in text)
        assertTrue(text, "App 88: no game process was started; the last launch step was: waiting for user response to ShowInterstitials" in text)
        assertEquals("Slow Racer", LogReader.lastGameIn(text))
    }

    @Test
    fun `noise after a clean exit is not a problem`() {
        val text = reader.review("session.log", session("== steam: the app asked for a clean exit", "== steam exited rc=134"), 8_000).text
        assertTrue(text, "Steam aborted itself" !in text)
    }

    @Test
    fun `the complaint is separated from the attached log`() {
        assertEquals("My mouse is gone", LogReader.complaintIn("My mouse is gone\n\nAttached file /a/b.zip:\n```\nLOG REVIEW DroidDeck: x\nmore\n```"))
    }
}
