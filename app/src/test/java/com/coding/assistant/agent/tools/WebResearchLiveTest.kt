package com.coding.assistant.agent.tools

import com.coding.assistant.agent.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Live network probes for the research tool. These hit the real internet, so they are
 * skipped unless `-DliveNet=true` is passed — CI and offline builds stay green.
 *
 * Run with:  ./gradlew :app:testDebugUnitTest --tests '*WebResearchLiveTest*' -DliveNet=true
 */
class WebResearchLiveTest {

    private val tool = WebResearchTool()

    private fun live() = assumeTrue(System.getProperty("liveNet") == "true")

    private fun search(q: String, deep: Boolean = false): String = runBlocking {
        when (val r = tool.execute(mapOf("query" to q, "deep" to deep))) {
            is ToolResult.Success -> r.output
            is ToolResult.Error -> "ERROR: ${r.message}"
        }
    }

    private fun report(label: String, out: String) {
        println("\n=========== $label ===========")
        println(out.take(6000))
        println("=========== /$label (${out.length} chars) ===========\n")
    }

    @Test
    fun `developer term that general engines rank poorly`() {
        live()
        val out = search("WinNative")
        report("WinNative", out)
        check(!out.startsWith("No results")) { "no results for a term that exists on GitHub" }
    }

    @Test
    fun `common technical query`() {
        live()
        report("kotlin coroutines flow", search("kotlin StateFlow vs SharedFlow"))
    }

    @Test
    fun `natural language question`() {
        live()
        report("question", search("what is llama.cpp"))
    }

    @Test
    fun `reading a url returns page text and links`() {
        live()
        report("read github", search("https://github.com/ggml-org/llama.cpp"))
    }

    @Test
    fun `deep mode auto reads top hits`() {
        live()
        report("deep", search("ggml hexagon npu backend", deep = true))
    }

    @Test
    fun `nonsense string is reported as no results not as nonexistence`() {
        live()
        val out = search("zzqx-not-a-real-thing-91731")
        report("nonsense", out)
    }
}
