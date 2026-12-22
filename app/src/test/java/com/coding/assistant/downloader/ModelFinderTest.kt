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
            assertTrue("$ram", ModelRanking.best(ModelCatalog.models, ram).minRamMb <= ram)
        }
        assertEquals("llama-3.2-1b-npu", ModelRanking.best(ModelCatalog.models, 1000).id)
    }

    @Test
    fun `newer beats older at the same size`() {
        val old = ModelCatalog.models.first { it.id == "qwen2.5-7b-npu" }
        val new = old.copy(id = "new", released = "2026-09-18")
        assertEquals("new", ModelRanking.best(listOf(old, new), 11300).id)
    }

    @Test
    fun `a proven model beats a slightly newer one nobody uses`() {
        val proven = ModelCatalog.models.first().copy(id = "proven", downloads = 2_000_000)
        val obscure = proven.copy(id = "obscure", released = "2026-12-01", downloads = 4_000)
        assertEquals("proven", ModelRanking.best(listOf(obscure, proven), 11300).id)
    }

    @Test
    fun `live scan`() = runBlocking {
        assumeTrue(System.getProperty("liveNet") == "true")
        for (ram in listOf(5500, 7400, 11300, 15300, 23000)) {
            val catalog = ModelFinder(Web(), library).find(ram)
            val all = ModelRanking.sorted(ModelRanking.merge(ModelCatalog.models, catalog.models), ram)
            println("== $ram MB, ${catalog.unsupported} need a newer runtime")
            all.take(8).forEach { println("  %.2f %s %s %s %dMB".format(ModelRanking.score(it, ram), it.name, it.hfRepo, it.released, it.fileSizeBytes shr 20)) }
            assertTrue(catalog.models.isNotEmpty())
        }
    }
}
