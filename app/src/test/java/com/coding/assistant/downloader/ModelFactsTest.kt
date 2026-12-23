package com.coding.assistant.downloader

import com.coding.assistant.net.Web
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ModelFactsTest {
    @Test
    fun `reads only the column of the model itself`() {
        val card = """
            |  | Gemma 4 26B A4B | Gemma 4 12B Unified | Gemma 4  E4B |
            | :---- | :---- | :---- | :---- |
            | LiveCodeBench v6 | 77.1% | **72.0%** | 52.0% |
            | Codeforces ELO | 1718 | 1659 | 940 |
        """.trimIndent()
        assertEquals(mapOf(Benchmark.LIVE_CODE to 72.0), ModelFactFinder.scoresIn(card, "gemma-4-12B-it"))
        assertEquals(mapOf(Benchmark.LIVE_CODE to 52.0), ModelFactFinder.scoresIn(card, "gemma-4-E4B-it"))
        assertTrue(ModelFactFinder.scoresIn(card, "gemma-4-31B-it").isEmpty())
    }

    @Test
    fun `reads html tables and labels in a later column`() {
        val html = "<table><tr><th></th><th>Qwen3.5-9B</th><th>Qwen3.5-4B</th></tr>" +
            "<tr><td style=\"a\"><div>Coding</div>LiveCodeBench v6</td><td>65.6</td><td>55.8</td></tr></table>"
        assertEquals(55.8, ModelFactFinder.scoresIn(html, "Qwen3.5-4B").getValue(Benchmark.LIVE_CODE), 0.0)
        val wide = "| Domain | Benchmark | Qwen3.5-9B | Tuned-9B (SFT) |\n| --- | --- | --- | --- |\n| Code | SWE Verified | 60.0 | 61.1 |\n"
        assertEquals(mapOf(Benchmark.SWE_VERIFIED to 61.1), ModelFactFinder.scoresIn(wide, "Tuned-9B"))
    }

    @Test
    fun `ignores ambiguous columns`() {
        val card = "| Test | X-4B Thinking | X-4B Fast |\n| --- | --- | --- |\n| LiveCodeBench | 40 | 30 |\n"
        assertTrue(ModelFactFinder.scoresIn(card, "X-4B").isEmpty())
    }

    @Test
    fun `picks the best result without tools and skips other tasks`() {
        val reply = """{"id":"a/b","evalResults":[{"error":"x"},
            {"data":{"dataset":{"id":"Idavidrein/gpqa","task_id":"diamond"},"value":71.5}},
            {"data":{"dataset":{"id":"Idavidrein/gpqa","task_id":"diamond"},"value":74.2,"notes":"High, With tools"}},
            {"data":{"dataset":{"id":"ScaleAI/SWE-bench_Pro","task_id":"SWE_Bench_Pro_hard"},"value":77.9}}]}"""
        val info = Web.json.decodeFromString<ModelFactFinder.Info>(reply)
        assertEquals(mapOf(Benchmark.GPQA to 71.5), ModelFactFinder.scoresIn(info.evalResults))
    }

    @Test
    fun `estimates follow the chip and real runs replace them`() {
        val small = ModelCatalog.models.first { it.id == "llama-3.2-1b-npu" }
        val big = ModelCatalog.models.first { it.id == "qwen2.5-7b-npu" }
        assertEquals(null, SpeedProfile().speedOf(big))
        val slow = SpeedProfile(memoryGbPerSecond = 30.0)
        val fast = SpeedProfile(memoryGbPerSecond = 60.0)
        assertEquals(2.0, fast.speedOf(big)!!.tokensPerSecond / slow.speedOf(big)!!.tokensPerSecond, 0.001)
        assertTrue(slow.speedOf(small)!!.tokensPerSecond > slow.speedOf(big)!!.tokensPerSecond)

        val used = slow.with(big, 10.0, typical = true)
        assertEquals(Speed(10.0, true), used.speedOf(big))
        assertFalse(used.speedOf(small)!!.measured)
        assertTrue(used.speedOf(small)!!.tokensPerSecond > slow.speedOf(small)!!.tokensPerSecond)
        assertEquals(slow.speedOf(small), slow.with(big, 1.0, typical = false).speedOf(small))
    }

    @Test
    fun `live facts`() = runBlocking {
        assumeTrue(System.getProperty("liveNet") == "true")
        val library = java.io.File("src/main/jniLibs/arm64-v8a/libllama.so")
        val models = ModelRanking.merge(ModelCatalog.models, ModelFinder(Web(), library).find(Chip(15300)).models)
        val facts = ModelFactFinder(Web()).find(models)
        models.forEach { println("FACT ${it.name} | ${it.hfRepo} | ${facts[it.id]}") }
        assertTrue(facts.values.any { it.scores.keys.any(Benchmark::coding) })
    }
}
