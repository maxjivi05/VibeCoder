package com.coding.assistant.downloader

import com.coding.assistant.net.Web
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ModelFinderTest {
    private val library = File("src/main/jniLibs/arm64-v8a/libllama.so")

    private fun repo(
        id: String,
        files: List<String>,
        template: String = "<|im_start|> tools",
        total: Long = 9_000_000_000,
        created: String = "2026-02-28T00:00:00.000Z",
    ) = ModelFinder.Repo(
        id = id, createdAt = created, downloads = 1000, gguf = ModelFinder.Gguf(total, "qwen35", template),
        siblings = files.map { ModelFinder.Sibling(it) },
    )

    private fun found(vararg repos: ModelFinder.Repo) = ModelFinder.candidates(repos.toList()).map { it.second }

    @Test
    fun `picks the npu friendly file and gives the projector its own name`() {
        val model = found(repo("unsloth/Qwen3.5-9B-GGUF", listOf("Qwen3.5-9B-Q4_K_M.gguf", "Qwen3.5-9B-Q4_0.gguf", "mmproj-F16.gguf"))).single()
        assertEquals("Qwen3.5-9B-Q4_0.gguf", model.fileName)
        assertEquals("mmproj-F16.gguf", model.mmprojSource)
        assertEquals("Qwen3.5-9B-Q4_0.mmproj.gguf", model.mmprojFile)
        assertEquals("Qwen3.5 9B", model.name)
        assertEquals(9.0, model.billions, 0.0)
    }

    @Test
    fun `skips models that cannot act as an agent and unsafe names`() {
        val file = listOf("a-Q4_0.gguf")
        assertTrue(
            found(
                repo("unsloth/X-4B-Base-GGUF", file),
                repo("unsloth/X-4B-MTP-GGUF", file),
                repo("bartowski/someone_X-4B-GGUF", file),
                repo("unsloth/X-4B-GGUF", file, template = "<|im_start|>"),
                repo("unsloth/Z-4B-GGUF", listOf("../a-Q4_0.gguf", "a-Q4_0-00001-of-00002.gguf")),
            ).isEmpty(),
        )
    }

    @Test
    fun `a new chat format is accepted when it takes tools`() {
        assertEquals("Y 4B", found(repo("unsloth/Y-4B-GGUF", listOf("a-Q4_0.gguf"), template = "tools unknown markers")).single().name)
    }

    @Test
    fun `the same model from two publishers is listed once with its first release`() {
        val file = listOf("m-Q4_0.gguf")
        val model = found(
            repo("unsloth/gemma-4-12b-it-GGUF", file, created = "2026-05-29T0"),
            repo("google/gemma-4-12B-it-qat-q4_0-gguf", file, created = "2026-06-05T0"),
        ).single()
        assertEquals("google/gemma-4-12B-it-qat-q4_0-gguf", model.hfRepo)
        assertEquals("2026-05-29", model.released)
    }

    @Test
    fun `the bundled runtime reports what it can load`() {
        assumeTrue(library.isFile)
        val names = library.inputStream().use(ModelFinder::namesIn)
        assertTrue(names.containsAll(listOf("gemma4", "qwen35", "qwen2", "llama", "gpt-oss")))
        assertFalse("not-a-model" in names)
    }

    @Test
    fun `recommendation always fits the device`() {
        for (ram in listOf(2700, 3700, 5500, 7400, 11300, 15300, 23000)) {
            assertTrue("$ram", ModelRanking.best(ModelCatalog.models, Chip(ram)).minRamMb <= ram)
        }
        assertEquals("llama-3.2-1b-npu", ModelRanking.best(ModelCatalog.models, Chip(1000)).id)
    }

    @Test
    fun `newer beats older at the same size`() {
        val old = ModelCatalog.models.first { it.id == "qwen2.5-7b-npu" }
        val new = old.copy(id = "new", released = "2026-09-18")
        assertEquals("new", ModelRanking.best(listOf(old, new), Chip(11300)).id)
    }

    @Test
    fun `a proven model beats a slightly newer one nobody uses`() {
        val proven = ModelCatalog.models.first().copy(id = "proven", downloads = 2_000_000)
        val obscure = proven.copy(id = "obscure", released = "2026-12-01", downloads = 4_000)
        assertEquals("proven", ModelRanking.best(listOf(obscure, proven), Chip(11300)).id)
    }

    private val fast = Chip(15300, npu = true, speeds = SpeedProfile(memoryGbPerSecond = 95.0))

    private fun sized(id: String, billions: Double, active: Double = billions) = ModelCatalog.models.first().copy(
        id = id, name = id, fileName = "$id.gguf", hfRepo = "x/$id", billions = billions, activeBillions = active,
        fileSizeBytes = (billions * 0.6e9).toLong(), minRamMb = ModelFinder.minRam((billions * 0.6e9).toLong()), mmprojFile = null,
    )

    @Test
    fun `each list asks for a different balance of ability and speed`() {
        val models = listOf(1.0, 2.0, 4.0, 6.0, 9.0, 12.0).map { sized("m$it", it) }
        val (best, fastest, capable) = RankGoal.entries.map { ModelRanking.sorted(models, fast, it).first().billions }
        assertTrue("$fastest < $best", fastest < best)
        assertTrue("$best < $capable", best < capable)
        assertEquals(12.0, capable, 0.0)
    }

    @Test
    fun `a model that would crowd the memory never leads`() {
        val models = listOf(sized("fits", 4.0), sized("crowded", 20.0, active = 3.0))
        assertFalse(fast.holds(models[1]))
        RankGoal.entries.forEach { assertEquals("$it", "fits", ModelRanking.sorted(models, fast, it).first().id) }
        assertTrue(fast.copy(ramMb = 23300).holds(models[1]))
    }

    @Test
    fun `a slower chip gets a smaller best model`() {
        val models = listOf(1.0, 2.0, 4.0, 9.0).map { sized("m$it", it) }
        val slow = fast.copy(speeds = SpeedProfile(memoryGbPerSecond = 15.0))
        assertTrue(ModelRanking.best(models, slow).billions < ModelRanking.best(models, fast).billions)
    }

    @Test
    fun `published results move models of the same size`() {
        val models = listOf("a", "b", "c").map { sized(it, 4.0) }
        val facts = mapOf("a" to 40.0, "b" to 50.0, "c" to 65.0).mapValues { ModelFacts(mapOf(Benchmark.LIVE_CODE to it.value)) }
        assertEquals(listOf("c", "b", "a"), ModelRanking.sorted(models, fast, RankGoal.CAPABLE, facts).map { it.id })
    }

    @Test
    fun `fastest is never slower than best and best never slower than most capable`() {
        val models = listOf(0.8, 1.2, 1.7, 2.0, 3.0, 4.0, 6.0, 8.0, 9.0, 12.0).map { sized("m$it", it) } + sized("moe", 9.0, active = 2.0)
        for (gb in listOf(3.0, 5.0, 10.0, 20.0, 40.0, 60.0, 95.0, 150.0, 300.0)) {
            val chip = fast.copy(speeds = SpeedProfile(memoryGbPerSecond = gb))
            val (best, fastest, capable) = RankGoal.entries.map { chip.speedOf(ModelRanking.sorted(models, chip, it).first())!!.tokensPerSecond }
            assertTrue("$gb: $fastest, $best, $capable", fastest >= best && best >= capable)
        }
    }

    @Test
    fun `tiny models do not lead even where everything is slow`() {
        val models = listOf(sized("tiny", 0.23), sized("small", 0.8))
        val slow = Chip(5500, speeds = SpeedProfile(memoryGbPerSecond = 20.0))
        assertEquals("small", ModelRanking.sorted(models, slow, RankGoal.FASTEST).first().id)
    }

    @Test
    fun `measured speed outranks the estimate`() {
        val models = listOf(sized("a", 2.0), sized("b", 2.0))
        val measured = fast.copy(speeds = fast.speeds.with(models[1], 200.0, typical = false))
        assertEquals("b", ModelRanking.sorted(models, measured, RankGoal.FASTEST).first().id)
    }

    @Test
    fun `live scan`() = runBlocking {
        assumeTrue(System.getProperty("liveNet") == "true")
        val gbPerSecond = mapOf(5500 to 20.0, 7400 to 30.0, 11300 to 60.0, 15300 to 95.0, 23000 to 95.0)
        for ((ram, speed) in gbPerSecond) {
            val chip = Chip(ram, npu = ram > 6000, speeds = SpeedProfile(speed))
            val catalog = ModelFinder(Web(), library).find(chip)
            val all = ModelRanking.merge(ModelCatalog.models, catalog.models)
            val facts = ModelFactFinder(Web()).find(all)
            assertTrue(catalog.models.isNotEmpty())
            for (goal in RankGoal.entries) {
                println("== $ram MB $goal of ${all.size}")
                val scores = ModelRanking.scores(all, chip, goal, facts)
                ModelRanking.sorted(all, chip, goal, facts).take(4).forEach {
                    println("  %.2f %s %s %dMB %.0f tok/s %s".format(scores[it.id], it.name, it.released, it.fileSizeBytes shr 20, chip.speedOf(it)!!.tokensPerSecond, facts[it.id]?.scores))
                }
            }
        }
    }
}
