package com.coding.assistant.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRankerTest {
    private fun rank(query: String, vararg hits: SearchHit) =
        SearchRanker.rank(query, hits.toList())

    private fun titlesOf(query: String, vararg hits: SearchHit) =
        rank(query, *hits).map { it.first.title }

    private val winnats = SearchHit(
        "Winnats Pass - Wikipedia",
        "https://en.wikipedia.org/wiki/Winnats_Pass",
        "Winnats Pass is a hill pass and limestone gorge in the Peak District of Derbyshire.",
    )
    private val winNativeRepo = SearchHit(
        "GitHub: WinNative-Emu/WinNative (Kotlin)",
        "https://github.com/WinNative-Emu/WinNative",
        "Windows emulation for Android ★120",
    )
    private val winNativeSite = SearchHit(
        "Download WinNative APK",
        "https://winlator.me/winnative/",
        "To ensure WinNative runs efficiently...",
    )

    @Test
    fun `stemmed near-miss is demoted below real matches`() {
        val ranked = rank("WinNative", winnats, winNativeRepo, winNativeSite)
        assertTrue("fuzzy hit must score <= 0", ranked.last().second <= 0)
        assertEquals(winnats, ranked.last().first)
        assertTrue("real matches must score > 0", ranked.first().second > 0)
    }

    @Test
    fun `exact name match outranks a sibling repo`() {
        val sibling = SearchHit(
            "GitHub: WinNative-Emu/Drivers (Python)",
            "https://github.com/WinNative-Emu/Drivers",
            "Turnip Drivers built by WinNative Development Team ★480",
        )
        assertEquals(
            winNativeRepo.title,
            titlesOf("WinNative", sibling, winNativeRepo).first(),
        )
    }

    @Test
    fun `official source beats seo post echoing the question`() {
        val seo = SearchHit(
            "What Is llama.cpp and Why It Powers Most Local AI Setups",
            "https://engineeredai.net/what-is-llama-cpp/",
            "The practical implication of what llama.cpp is doing...",
        )
        val official = SearchHit(
            "GitHub - ggml-org/llama.cpp",
            "https://github.com/ggml-org/llama.cpp",
            "LLM inference in C/C++",
        )
        assertEquals(official.title, titlesOf("what is llama.cpp", seo, official).first())
    }

    @Test
    fun `common words matching inside one word do not count as a match`() {
        val junk = SearchHit(
            "notrealthings - YouTube",
            "https://www.youtube.com/@Notrealthing",
            "I upload most realistic things on my account",
        )
        assertTrue(rank("zzqx-not-a-real-thing-91731", junk).first().second <= 0)
    }

    @Test
    fun `multi word technical query keeps relevant hits positive`() {
        val hit = SearchHit(
            "StateFlow vs SharedFlow in Compose",
            "https://valueof.io/blog/stateflow-vs-sharedflow-jetpack-compose",
            "When to use Kotlin's StateFlow vs SharedFlow.",
        )
        assertTrue(rank("kotlin StateFlow vs SharedFlow", hit).first().second > 0)
    }

    @Test
    fun `empty input is handled`() {
        assertTrue(SearchRanker.rank("anything", emptyList()).isEmpty())
    }
}
