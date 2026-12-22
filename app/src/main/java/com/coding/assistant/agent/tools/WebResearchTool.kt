package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.flag
import com.coding.assistant.agent.word
import com.coding.assistant.net.Web
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

class WebResearchTool(
    private val web: Web,
    private val workspace: ToolWorkspace,
    githubToken: () -> String?,
) : AgentTool {
    private val engines = SearchEngines(web, githubToken)

    override val name = "execute_web_research"
    override val description =
        "Search the web, or read a page when query is a URL. Set deep to true to also read the top results."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "query" to ToolProperty("string", "Search words, or a full http(s) URL to read"),
            "deep" to ToolProperty("boolean", "Also read the top results"),
        ),
        required = listOf("query"),
    )
    override val timeoutSeconds = 120L

    override suspend fun execute(args: ToolArgs): ToolResult {
        val query = args.word("query", "url") ?: return ToolResult.Error("Missing required arg: query")
        return try {
            val isUrl = query.startsWith("http://") || query.startsWith("https://")
            if (isUrl) ToolResult.Success(readPage(query, workspace.resultLimit - LINK_ROOM, MAX_LINKS))
            else search(query, args.flag("deep"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Error("Web research failed: ${e.message}")
        }
    }

    private suspend fun readPage(url: String, maxText: Int, maxLinks: Int): String {
        val page = web.fetch(url)
        if (page.code !in 200..299) throw IOException("$url answered HTTP ${page.code}")
        val readable = page.type.isBlank() || readableType.containsMatchIn(page.type)
        if (!readable) throw IOException("$url is ${page.type}, not a readable page")
        if (!page.type.contains("html")) return "URL: ${page.url}\n---\n${clip(page.body, maxText)}"
        val content = PageReader.read(page.body, page.url, maxLinks)
        return buildString {
            appendLine("Title: ${content.title}")
            appendLine("URL: ${page.url}")
            appendLine("---")
            appendLine(clip(content.text.ifBlank { "(the page has no readable text; it may need JavaScript)" }, maxText))
            if (content.links.isNotEmpty()) {
                appendLine("--- links on this page")
                content.links.forEach { (href, label) -> appendLine("- $label: $href") }
            }
        }.trimEnd()
    }

    private fun clip(text: String, max: Int): String {
        val limit = max.coerceAtLeast(500)
        return if (text.length <= limit) text else text.take(limit) + "\n... (${text.length - limit} more characters)"
    }

    private class Sweep(val hits: List<SearchHit>, val failed: List<String>)

    private suspend fun sweep(query: String): Sweep = coroutineScope {
        val results = engines.all.map { (name, search) ->
            async {
                val found = try {
                    withTimeoutOrNull(ENGINE_TIMEOUT_MS) { search(query) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                name to found
            }
        }.awaitAll()
        val hits = results.flatMap { it.second.orEmpty() }.filter { it.url.startsWith("http") }.distinctBy { it.url }
        Sweep(hits, results.filter { it.second == null }.map { it.first })
    }

    private suspend fun search(query: String, deep: Boolean): ToolResult {
        val sweep = sweep(query)
        val ranked = SearchRanker.rank(query, sweep.hits)
        val hits = ranked.filter { it.second > 0 }.map { it.first }.take(MAX_RESULTS)
        val failed = if (sweep.failed.isEmpty()) "" else " Not available: ${sweep.failed.joinToString()}."
        if (hits.isEmpty()) {
            if (sweep.failed.size == engines.all.size) {
                return ToolResult.Error("No search engine could be reached. This says nothing about whether \"$query\" exists.")
            }
            val weak = ranked.take(3).joinToString("") { "\n- ${it.first.title}: ${it.first.url}" }
            return ToolResult.Success(
                "Nothing matched \"$query\".$failed Say that the search found nothing, not that it does not exist." +
                    if (weak.isEmpty()) "" else "\nUnrelated results:$weak",
            )
        }
        return ToolResult.Success(
            buildString {
                appendLine("Results for \"$query\".$failed")
                hits.forEachIndexed { i, hit ->
                    appendLine("${i + 1}. ${hit.title}\n   ${hit.url}")
                    if (hit.snippet.isNotEmpty()) appendLine("   ${hit.snippet}")
                }
                if (deep) append(readTop(hits)) else append("Pass one of these URLs as query to read it.")
            }.trimEnd(),
        )
    }

    private suspend fun readTop(hits: List<SearchHit>): String = coroutineScope {
        val room = (workspace.resultLimit / 2 / DEEP_PAGES).coerceAtLeast(700)
        hits.take(DEEP_PAGES).map { hit ->
            async {
                val text = try {
                    readPage(hit.url, room, 0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Could not read: ${e.message}"
                }
                "\n### ${hit.title} (${hit.url})\n$text\n"
            }
        }.awaitAll().joinToString("")
    }

    private companion object {
        const val MAX_RESULTS = 8
        const val MAX_LINKS = 15
        const val LINK_ROOM = 1_800
        const val DEEP_PAGES = 3
        const val ENGINE_TIMEOUT_MS = 12_000L
        val readableType = Regex("text/|json|xml|javascript|yaml|toml")
    }
}
