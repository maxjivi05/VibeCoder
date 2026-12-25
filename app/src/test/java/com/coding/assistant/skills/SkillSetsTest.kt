package com.coding.assistant.skills

import com.coding.assistant.logs.LogReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillSetsTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val source = File("../skill-sets/droiddeck")
    private var version = 1
    private var online = true
    private var damaged = false
    private var gate: CompletableDeferred<Unit>? = null

    @After fun stop() = scope.cancel()

    private fun about(extra: String = "") =
        """{"id":"droiddeck","name":"DroidDeck","description":"Logs","version":$version,"mention":"droid ?deck","files":["^droiddeck-bionic\\.log$"],"lines":["^DroidDeck session"]$extra}"""

    private fun open() = SkillSets(
        File(temp.root, "sets"), File(temp.root, "cache"), scope,
        { if (online) """{"sets":[${about(""","url":"https://x.example/a.zip","bytes":100""")},{"id":"later","name":"L","description":"D","format":99,"url":"u"}]}""" else throw IOException("offline") },
        { _, target, onProgress ->
            onProgress(40)
            gate?.await()
            ZipOutputStream(target.outputStream()).use { zip ->
                fun add(name: String, body: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(body); zip.closeEntry() }
                add("set.json", about().toByteArray())
                if (!damaged) source.walkTopDown().filter { it.isFile && it.name != "set.json" }.forEach { add(it.relativeTo(source).path, it.readBytes()) }
                add("../escape.md", "x".toByteArray())
            }
        },
    )

    private suspend fun SkillSets.settled() = withTimeout(20_000) { entries.first { it.first().progress == null && (it.first().installed == version || it.first().error != null) } }.first()

    @Test
    fun `offers downloads and reads a set then works offline after a restart`() = runBlocking {
        val sets = open()
        val answer = async(Dispatchers.Default) { sets.suggest { it.isMentioned("My Droid Deck crashes") } }
        withTimeout(20_000) { sets.offer.first { it == "droiddeck" } }
        gate = CompletableDeferred()
        sets.install("droiddeck")
        assertEquals(0.4f, withTimeout(20_000) { sets.entries.first { it.first().progress == 0.4f } }.first().progress!!, 0f)
        gate!!.complete(Unit)
        assertTrue(answer.await())
        assertNull(sets.offer.value)
        assertEquals(listOf("droiddeck"), sets.entries.value.map { it.set.id })
        online = false
        val again = open()
        assertEquals(1, again.entries.value.single().installed)
        assertTrue(again.skills.all { it.builtIn && it.set == "DroidDeck" } && again.skills.size == 2)
        assertTrue(again.archiveOf(again.packs.single())!!.settings.size > 100)
        assertFalse(again.suggest { true })
        assertFalse(File(temp.root, "escape.md").exists() || File(temp.root, "sets/escape.md").exists())
        again.delete("droiddeck")
        assertTrue(again.skills.isEmpty() && again.packs.isEmpty() && again.entries.value.single().canDownload)
    }

    @Test
    fun `an update is offered once and a damaged one keeps the old set`() = runBlocking {
        val sets = open()
        sets.refresh()
        sets.install("droiddeck")
        sets.settled()
        version = 2
        sets.refresh(force = true)
        assertTrue(sets.entries.value.single().hasUpdate)
        damaged = true
        sets.install("droiddeck")
        assertNotNull(sets.settled().error)
        assertEquals(1, sets.entries.value.single().installed)
        assertEquals(2, sets.skills.size)
        val answer = async(Dispatchers.Default) { sets.suggest { true } }
        withTimeout(20_000) { sets.offer.first { it != null } }
        sets.decline()
        assertFalse(answer.await())
        assertFalse(sets.suggest { true })
        damaged = false
        sets.install("droiddeck")
        assertEquals(2, sets.settled().installed)
    }

    @Test
    fun `a cancelled download can be started again`() = runBlocking {
        val sets = open()
        sets.refresh()
        gate = CompletableDeferred()
        sets.install("droiddeck")
        withTimeout(20_000) { sets.entries.first { it.first().progress == 0.4f } }
        sets.cancel("droiddeck")
        withTimeout(20_000) { sets.entries.first { it.first().progress == null } }
        assertNull(sets.entries.value.single().installed)
        gate = null
        sets.install("droiddeck")
        assertEquals(1, sets.settled().installed)
    }

    @Test
    fun `knows whose log it is without the set`() = runBlocking {
        val sets = open()
        sets.refresh()
        val set = sets.entries.value.single().set
        val reader = LogReader { emptyList() }
        assertTrue(reader.belongsTo(set, "x", temp.newFile("droiddeck-bionic.log").apply { writeText("a") }))
        assertFalse(reader.belongsTo(set, "x", temp.newFile("other.log").apply { writeText("a") }))
        assertTrue(reader.isPasted(set, "DroidDeck session report\nx"))
        assertFalse(reader.isPasted(set, "hello"))
    }
}
