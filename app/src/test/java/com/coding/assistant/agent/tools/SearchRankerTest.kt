package com.coding.assistant.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Offline tests for search relevance. These encode the failures seen against the live web:
 * they are what stops the model reading nine irrelevant hits before the real answer.
 */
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

    /**
     * The reported failure: searching "WinNative" returned nine pages about "Winnats Pass"
     * ahead of the project of that exact name, so the model concluded the term was unrelated.
     */
    @Test
    fun `stemmed near-miss is demoted below real matches`() {
        val ranked = rank("WinNative", winnats, winNativeRepo, winNativeSite)
        assertTrue("fuzzy hit must score <= 0", ranked.last().second <= 0)
        assertEquals(winnats, ranked.last().first)
        assertTrue("real matches must score > 0", ranked.first().second > 0)
    }

    /** A repo literally named the query beats a more-starred sibling that merely mentions it. */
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

    /** Question wording must not outrank the thing being asked about. */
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

    /**
     * Substring matching let "not", "real" and "thing" all match inside the single word
     * "notrealthings", scoring an unrelated channel as a 60%-coverage hit for a nonsense query.
     */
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
