package com.coding.assistant.logs

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KnownReportsTest {
    private val pack = LogPack.parse(File("src/main/assets/logs/droiddeck.json").readText())
    private val releases = """[{"tag_name":"0.5.0","published_at":"2026-10-18T00:00:00Z"},{"tag_name":"0.6.0","published_at":"2026-10-22T00:00:00Z"},
        {"tag_name":"fex-2609-r1","published_at":"2026-10-23T00:00:00Z"},{"tag_name":"0.7.0","published_at":"2026-11-08T00:00:00Z"}]"""

    private fun item(number: Int, title: String, body: String, merged: String?, state: String = "closed") =
        """{"number":$number,"title":"$title","body":"$body","state":"$state","html_url":"https://github.com/x/$number","closed_at":"2026-10-20T00:00:00Z","pull_request":{"merged_at":${merged?.let { "\"$it\"" }}}}"""

    private fun topic(problem: String, version: String?) = KnownReports.Topic(problem.substringBefore(' '), emptyList(), listOf("Pathogenic", "Sentry"), problem, version)

    private fun look(version: String?, vararg items: String) = runBlocking {
        KnownReports { url -> if ("releases" in url) releases else """{"items":[${items.joinToString(",")}]}""" }.look(pack, topic("Pathogenic closes after ten seconds", version))!!.text
    }

    @Test
    fun `a fix is tied to the first release after it`() {
        val fix = item(1626, "Keep Sentry for Godot games", "Pathogenic closes after launch", "2026-10-26T00:00:00Z")
        look("0.6.0", fix).let { assertTrue(it, "FIX, in DroidDeck 0.7.0 and newer, NOT in the version of the log" in it && "newest DroidDeck is 0.7.0" in it) }
        look("0.7.0", fix).let { assertTrue(it, "already in 0.7.0" in it) }
        look("0.7.0", item(2, "Pathogenic closes", "", "2026-12-01T00:00:00Z")).let { assertTrue(it, "only in the Preview" in it) }
    }

    @Test
    fun `abandoned and unrelated reports are left out`() {
        val text = look("0.6.0", item(1, "Pathogenic closes", "", null), item(2, "Unrelated mouse work", "", "2026-10-19T00:00:00Z"), item(3, "Pathogenic closes on launch", "", null, "open"))
        assertTrue(text, "/1)" !in text && "/2)" !in text && "/3)" in text && "not in any build yet" in text)
    }

    @Test
    fun `searches stay short and safe`() {
        assertEquals("Slay the Spire 2", KnownReports.plain("Slay the Spire 2 \"crash\" repo:other/x"))
    }

    @Test
    fun `no network gives nothing`() {
        assertNull(runBlocking { KnownReports { error("offline") }.look(pack, topic("a", null)) })
    }

    @Test
    fun `an exact phrase counts more than loose words`() {
        val reports = listOf(
            KnownReport(1, "Racer installation notes and a long path to a race", state = "open"),
            KnownReport(2, "Store games", body = "It stops with: Installation path is too long, installation path again", state = "open"),
        )
        assertEquals(2, KnownReports.rank(reports, "It says installation path is too long").first().number)
    }

    @Test
    fun `a solved report is told from one closed without an answer`() {
        fun issue(reason: String) = """{"number":9,"title":"Pathogenic closes","state":"closed","state_reason":"$reason","closed_at":"2026-10-25T00:00:00Z"}"""
        assertTrue("so DroidDeck 0.7.0 or newer should have it" in look("0.6.0", issue("completed")))
        assertTrue("closed without a known fix" in look("0.6.0", issue("not_planned")))
    }

    @Test
    fun `fixes newer than the log are searched with any of the keywords`() {
        val asked = ArrayList<String>()
        runBlocking {
            KnownReports { url -> asked += java.net.URLDecoder.decode(url, "UTF-8"); if ("releases" in url) releases else """{"items":[]}""" }.look(pack, topic("Pathogenic closes", "0.5.0"))
        }
        assertTrue("$asked", asked.any { "is:pr is:merged merged:2026-10-18..2026-12-02 (Pathogenic OR Sentry)" in it })
        assertTrue("${asked.size}", asked.size <= 8)
    }

    @Test
    fun `matches are told from look-alikes`() {
        val topic = KnownReports.Topic("Slow Racer", emptyList(), listOf("mouse"), "Mouse cursor disappears", "0.5.0")
        assertEquals("SAME GAME", KnownReports.matchOf(KnownReport(1, "Slow Racer hangs"), topic))
        assertEquals("SAME SYMPTOM WORDS", KnownReports.matchOf(KnownReport(2, "The mouse cursor disappears in games"), topic))
        assertNull(KnownReports.matchOf(KnownReport(3, "Battle.net installs again"), topic))
        val weak = KnownReports.render("DroidDeck", listOf(KnownReport(3, "Battle.net installs again") to null), listOf(AppRelease("0.5.0", "2026-10-18"), AppRelease("0.6.0", "2026-10-22")), "0.5.0")
        assertTrue(weak, "NO REPORT CLEARLY MATCHES" in weak && "Update DroidDeck to 0.6.0" in weak)
    }

    @Test
    fun `old versions are told apart by number`() {
        assertTrue(KnownReports.isOlder("0.1.7", "0.9.0"))
        assertTrue(KnownReports.isOlder("0.8.0085", "0.9.0"))
        assertTrue(KnownReports.isOlder("0.9", "0.10.0"))
        assertEquals(listOf(false, false, false), listOf("0.9.0", "0.9.1", "preview").map { KnownReports.isOlder(it, "0.9.0") })
        val unlisted = KnownReports.render("DroidDeck", emptyList(), listOf(AppRelease("0.5.0", "2026-10-18")), "0.1.7")
        assertTrue(unlisted, "Update DroidDeck to 0.5.0" in unlisted)
    }

    private val archive = AppArchive(
        "2026-12-25", listOf(AppRelease("0.5.0", "2026-10-18T00:00:00Z"), AppRelease("0.6.0", "2026-10-22T00:00:00Z")),
        reports = listOf(
            KnownReport(7, "Keep Pathogenic open", body = "Pathogenic closes after launch", state = "closed", pull = KnownReport.Pull("2026-10-20T00:00:00Z")),
            KnownReport(8, "Pathogenic closes on old builds", state = "closed", pull = KnownReport.Pull("2026-09-01T00:00:00Z")),
        ),
    )

    @Test
    fun `without internet the archive answers and one failure ends the tries`() {
        var tries = 0
        val found = runBlocking { KnownReports({ archive }) { tries++; throw java.io.IOException("offline") }.look(pack, topic("Pathogenic closes", "0.5.0")) }!!
        assertEquals(1, tries)
        assertTrue(found.text, !found.online && found.clear && "no internet" in found.text && "in DroidDeck 0.6.0 and newer" in found.text && "pull/7)" in found.text && "pull/8)" !in found.text)
    }

    @Test
    fun `online the archive fills in what the search missed`() {
        val found = runBlocking { KnownReports({ archive }) { url -> if ("releases" in url) releases else """{"items":[]}""" }.look(pack, topic("Pathogenic closes", "0.5.0")) }!!
        assertTrue(found.text, found.online && "no internet" !in found.text && "pull/7)" in found.text)
    }

    @Test
    fun `an unknown problem without a log is not called a log`() {
        val found = runBlocking { KnownReports({ AppArchive("2026-12-25") }) { url -> if ("releases" in url) releases else """{"items":[]}""" }.look(pack, KnownReports.Topic(null, emptyList(), listOf("zebra"), "zebra", null, log = false)) }!!
        assertTrue(found.text, !found.clear && "may be a new one" in found.text)
    }
}
