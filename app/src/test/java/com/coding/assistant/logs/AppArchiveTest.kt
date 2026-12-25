package com.coding.assistant.logs

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppArchiveTest {
    private val pack = LogPack.parse(File("../skill-sets/droiddeck/logs.json").readText())
    private val archive = AppArchive.parse(File("../skill-sets/droiddeck/${pack.archive}").readText())

    @Test
    fun `the archive holds releases, settings, notes and fixes`() {
        assertTrue(archive.releases.size > 10 && archive.settings.size > 100 && archive.guides.size > 50 && archive.reports.count { it.merged != null } > 1_000)
        assertTrue(archive.reports.none { "@" in it.title })
    }

    @Test
    fun `settings are found by what the user says`() {
        fun names(problem: String) = archive.settingsFor("$problem ${pack.wordsFor(problem).joinToString(" ")}").map { it.name }
        assertTrue("${names("The controller rumble is too weak")}", "Game vibration" in names("The controller rumble is too weak"))
        assertTrue("${names("Android kills background processes")}", "Child-process limit" in names("Android kills background processes"))
        assertEquals(emptyList<String>(), names("hello"))
    }

    @Test
    fun `facts give real places and shrink when there is little room`() {
        val full = archive.facts(pack, "Which FEX preset helps", 60_000)
        assertTrue(full, "Components › Default profile" in full && "Only these settings exist" in full)
        assertTrue(archive.facts(pack, "Which FEX preset helps", 0).length < full.length / 2)
    }

    @Test
    fun `every setting path in the guides is real`() {
        val real = archive.settings.map { it.name.lowercase().replace(":", "") }
        val text = listOf("droiddeck", "droiddeck-issues").joinToString("\n") { File("../skill-sets/droiddeck/skills/$it.md").readText() } + pack.signs.joinToString("\n") { it.fix }
        val named = Regex("""Settings > (?:Performance|Overview|Developer|Controller) > ([A-Z][\w' -]+)""").findAll(text).map { it.groupValues[1].trim().lowercase() }.toList()
        assertTrue("$named", named.size > 3)
        named.forEach { name -> assertTrue(name, real.any { it.startsWith(name) || name.startsWith(it) || it.startsWith(name.substringBefore(" on")) }) }
    }

    @Test
    fun `offline the real archive finds the fix of a real problem`() {
        val problem = "Steam menu is very laggy on Snapdragon 8 Gen 2 since 0.5.0, Steam is pinned to one core"
        val topic = KnownReports.Topic(null, emptyList(), listOf("pinned", "core", "Steam menu"), problem, "0.6.0", log = false)
        val found = runBlocking { KnownReports({ archive }) { throw java.io.IOException("offline") }.look(pack, topic) }!!
        assertTrue(found.text, !found.online && found.clear && "pull/1441" in found.text)
    }
}
