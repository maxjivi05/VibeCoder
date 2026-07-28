package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Web research tool that can actually browse: search the web, open a URL and read its
 * readable text, AND surface the links found on that page (with their real URLs) so the
 * agent can follow them and drill deeper — call the tool again with a link to read it.
 */
class WebResearchTool : AgentTool {
    /** User's GitHub token when configured — raises API rate limits for repo search. */
    var githubToken: String? = null

    override val name: String = "execute_web_research"
    override val description: String =
        "Browse and research the web — USE THIS whenever you are not certain what something is. " +
        "Pass a SEARCH QUERY to get ranked results (title, URL, snippet) drawn from a web index, " +
        "GitHub repositories and Wikipedia, or a full URL to READ that page — you get its " +
        "readable text PLUS the links found on the page, each with its URL. To research deeply: " +
        "search, open a result URL, then follow the on-page links by calling this tool again " +
        "with their URLs, repeating until you have the answer. Set \"deep\": true on a search to " +
        "auto-read the top results in a single call. Unknown library/tool/product/error names " +
        "are exactly what this is for."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "query" to ToolProperty(
                type = "string",
                description = "A search term, or a full URL starting with http:// or https:// to read that page",
            ),
            "deep" to ToolProperty(
                type = "boolean",
                description = "Optional. For a search query, also auto-read the top few results and return their content in one call (default false).",
            ),
        ),
        required = listOf("query"),
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Desktop UA — search engines return proper organic results for it. Mobile UAs make
    // Bing serve trending-news filler for natural-language/question queries.
    private val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val query = args["query"]?.toString()?.trim()
                ?: return@withContext ToolResult.Error("Missing required arg: query")
            val deep = when (val d = args["deep"]) {
                is Boolean -> d
                is String -> d.equals("true", ignoreCase = true)
                else -> false
            }

            val isUrl = query.startsWith("http://") || query.startsWith("https://")
            val result = if (isUrl) readPage(query) else searchWeb(query, deep)
            ToolResult.Success(result)
        } catch (e: Exception) {
            ToolResult.Error("Web research failed: ${e.message}")
        }
    }

    // ------------------------------------------------------------------
    // Read a page: readable text + the links on it (so the agent can follow them).
    // ------------------------------------------------------------------

    private fun readPage(url: String, maxText: Int = 6000, maxLinks: Int = 25): String {
        val html = httpGet(url) ?: return "Could not fetch $url"
        val doc = Jsoup.parse(html, url)

        val title = doc.title()
        doc.select("script, style, noscript, svg, iframe").remove()

        // Main readable content, falling back to the whole body.
        val main = doc.select("main, article, [role=main], #content, .content, .post, .article-body")
            .firstOrNull() ?: doc.body()
        val text = (main?.text() ?: "").trim()

        // Prefer content links (inside the article body); supplement from the whole page
        // only if the body yielded too few — this favours real research links over nav chrome.
        val links = LinkedHashMap<String, String>()
        (main ?: doc).let { collectLinks(it, url, maxLinks, links) }
        if (links.size < maxLinks) collectLinks(doc, url, maxLinks, links)

        return buildString {
            appendLine("Title: $title")
            appendLine("URL: $url")
            appendLine()
            appendLine("--- PAGE TEXT ---")
            appendLine(text.take(maxText))
            if (text.length > maxText) appendLine("... [text truncated, ${text.length} chars total]")
            if (links.isNotEmpty()) {
                appendLine()
                appendLine("--- LINKS ON THIS PAGE (call execute_web_research with a URL to follow one) ---")
                links.forEach { (href, label) -> appendLine("- $label -> $href") }
            }
        }
    }

    // Junk/utility URL fragments that aren't worth following for research.
    private val junkUrl = Regex(
        "(Special:|/w/index\\.php|action=edit|action=history|oldid=|&returnto=|/login|/signin|" +
            "/signup|/register|MobileOptions|/wiki/(Help|Wikipedia|Portal|Template|Category|File|Talk):|" +
            "javascript:|mailto:)",
        RegexOption.IGNORE_CASE,
    )

    // Search engines / social / auth hosts. Never surface these as followable links —
    // otherwise the model "follows" a page's Google/Bing/Yahoo/social chrome and ends up
    // searching search engines (google-on-google) instead of researching the topic.
    private val skipHost = Regex(
        "(^|\\.)(google\\.|bing\\.|yahoo\\.|duckduckgo\\.|mojeek\\.|baidu\\.|yandex\\.|ecosia\\.|" +
            "facebook\\.|twitter\\.|x\\.com|instagram\\.|linkedin\\.|pinterest\\.|reddit\\.com/login|" +
            "youtube\\.com/(account|signin)|accounts\\.|login\\.|t\\.co)",
        RegexOption.IGNORE_CASE,
    )

    private fun isSkippableHost(url: String): Boolean = runCatching {
        val host = java.net.URI(url).host ?: return false
        skipHost.containsMatchIn(host) || skipHost.containsMatchIn(url)
    }.getOrDefault(false)

    /** Collect absolute, deduped, followable links from [scope] into [into] (http(s), real text). */
    private fun collectLinks(
        scope: org.jsoup.nodes.Element,
        baseUrl: String,
        limit: Int,
        into: MutableMap<String, String>,
    ) {
        val base = baseUrl.substringBefore("#")
        for (a in scope.select("a[href]")) {
            if (into.size >= limit) break
            val href = a.absUrl("href").ifBlank { a.attr("href") }.substringBefore("#")
            if (!href.startsWith("http")) continue
            if (href == base || into.containsKey(href)) continue
            if (junkUrl.containsMatchIn(href)) continue
            if (isSkippableHost(href)) continue                     // no search-engine/social chrome
            val label = a.text().trim().ifBlank { a.attr("title").trim() }
            if (label.length < 3) continue                          // skip icon/empty links
            into[href] = label.take(80)
        }
    }

    // ------------------------------------------------------------------
    // Search (DuckDuckGo, with clean target URLs). Optionally deep-read top hits.
    // ------------------------------------------------------------------

    private data class SearchHit(val title: String, val url: String, val snippet: String)

    private fun searchWeb(query: String, deep: Boolean): String {
        val sweep = webSweep(query)
        val hits = sweep.hits
        if (hits.isEmpty()) {
            // Blocked engines and a genuine empty index are completely different facts, and
            // conflating them is what makes the assistant assert that something isn't real.
            return if (sweep.blocked.isNotEmpty()) {
                "SEARCH UNAVAILABLE for \"$query\". Engines tried: ${sweep.tried.joinToString(", ")}; " +
                    "blocked by anti-bot checks: ${sweep.blocked.joinToString(", ")}. " +
                    "This is a network/blocking failure, NOT evidence that \"$query\" does not exist. " +
                    "Tell the user the search could not be completed, or retry with different wording."
            } else {
                "No results found for \"$query\" from: ${sweep.tried.joinToString(", ")}. " +
                    "The search worked but matched nothing — say exactly that. Do NOT state that " +
                    "\"$query\" does not exist; it may be private, internal, or very new. Consider " +
                    "searching the user's workspace with grep, or asking them for context."
            }
        }

        val sb = StringBuilder()
        sb.appendLine("Search results for: $query  (sources: ${sweep.tried.joinToString(", ")})")
        if (sweep.blocked.isNotEmpty()) {
            sb.appendLine("(blocked, not consulted: ${sweep.blocked.joinToString(", ")})")
        }
        sb.appendLine()
        hits.forEachIndexed { i, h ->
            sb.appendLine("${i + 1}. ${h.title}")
            sb.appendLine("   URL: ${h.url}")
            if (h.snippet.isNotEmpty()) sb.appendLine("   ${h.snippet}")
            sb.appendLine()
        }

        if (deep) {
            sb.appendLine("--- AUTO-READ TOP RESULTS ---")
            for (h in hits.take(3)) {
                sb.appendLine()
                sb.appendLine("### ${h.title} (${h.url})")
                sb.appendLine(runCatching { readPage(h.url, maxText = 2200, maxLinks = 10) }
                    .getOrElse { "Could not read: ${it.message}" })
            }
        } else {
            sb.appendLine("Tip: call execute_web_research again with one of the URLs above to read it, " +
                "or set \"deep\": true to auto-read the top results.")
        }
        return sb.toString()
    }

    /** Outcome of a search sweep: hits plus which engines were reachable. */
    private data class SweepResult(
        val hits: List<SearchHit>,
        val tried: List<String>,
        val blocked: List<String>,
    )

    /**
     * Query several independent sources and merge.
     *
     * Bing and DuckDuckGo now answer scrapers with a captcha interstitial (HTTP 200/202 with
     * a challenge body), so a first-wins chain over them silently degraded to "no results" —
     * which the model reported as "that doesn't exist". This runs a scrape-friendly engine
     * plus two JSON APIs that don't gate bots, and reports blocked engines separately from
     * a genuine zero-result answer.
     */
    private fun webSweep(query: String): SweepResult {
        val q = URLEncoder.encode(query, "UTF-8")
        val tried = mutableListOf<String>()
        val blocked = mutableListOf<String>()
        val hits = LinkedHashMap<String, SearchHit>()

        fun consume(engine: String, produced: List<SearchHit>, wasBlocked: Boolean = false) {
            tried += engine
            if (wasBlocked) blocked += engine
            produced.forEach { hits.putIfAbsent(it.url, it) }
        }

        // Mojeek: independent index, scrape-friendly, good on natural-language queries.
        consume("Mojeek", mojeek(q))
        // GitHub: the highest-signal source for developer names that general engines bury.
        consume("GitHub", githubRepos(query))

        if (hits.isEmpty()) {
            val bingHtml = httpGet("https://www.bing.com/search?q=$q&setlang=en")
            consume("Bing", if (isChallengePage(bingHtml)) emptyList() else parseBing(bingHtml),
                isChallengePage(bingHtml))

            val ddgHtml = httpGet("https://html.duckduckgo.com/html/?q=$q")
            consume("DuckDuckGo", if (isChallengePage(ddgHtml)) emptyList() else parseDdg(ddgHtml),
                isChallengePage(ddgHtml))

            val liteHtml = httpGet("https://lite.duckduckgo.com/lite/?q=$q")
            consume("DuckDuckGo Lite", if (isChallengePage(liteHtml)) emptyList() else parseDdg(liteHtml),
                isChallengePage(liteHtml))

            consume("Wikipedia", wikipedia(query))
        }

        return SweepResult(dropFiller(hits.values.toList()), tried, blocked)
    }

    // Pure-noise SEO domains that carry no informational value for research/coding queries
    // (crossword solvers, wallpaper dumps, lyric mills, content farms). Filtered from
    // results so they don't rank above real sources or waste a deep-read slot.
    private val fillerDomain = Regex(
        "(crossword|wordplays|wallpaper|lyrics|azlyrics|answers\\.com|" +
        "coursehero|scribd|slideshare|quizlet|pinterest\\.|tumblr\\.|" +
        "genius\\.com|dictionary\\.com/browse|thesaurus\\.com)",
        RegexOption.IGNORE_CASE,
    )

    /** Remove obvious filler-domain hits, but never return empty — keep originals if all filtered. */
    private fun dropFiller(hits: List<SearchHit>): List<SearchHit> {
        val kept = hits.filterNot { fillerDomain.containsMatchIn(it.url) }
        return if (kept.isNotEmpty()) kept else hits
    }

    private fun mojeek(encodedQuery: String): List<SearchHit> {
        val html = httpGet("https://www.mojeek.com/search?q=$encodedQuery") ?: return emptyList()
        val doc = Jsoup.parse(html, "https://www.mojeek.com/")
        val out = ArrayList<SearchHit>()
        val seen = HashSet<String>()
        // Each result: <li> … <h2><a class="title" href="…">Title</a></h2> <p class="s">snippet</p>
        for (a in doc.select("a.title[href]")) {
            val url = a.absUrl("href")
            if (!url.startsWith("http") || url.contains("mojeek.com") || !seen.add(url)) continue
            val li = a.parents().firstOrNull { it.tagName() == "li" }
            val snippet = li?.selectFirst("p.s")?.text()
                ?: li?.select("p")?.firstOrNull { !it.hasClass("i") }?.text().orEmpty()
            out.add(SearchHit(a.text().trim().take(120).ifBlank { url }, url, snippet.trim().take(300)))
            if (out.size >= 10) break
        }
        return out
    }

    private fun parseBing(html: String?): List<SearchHit> {
        if (html == null) return emptyList()
        val doc = Jsoup.parse(html, "https://www.bing.com/")
        val out = ArrayList<SearchHit>()
        val seen = HashSet<String>()
        // b_algo is the classic organic-result container; the looser selectors catch the
        // newer markup Bing serves to some clients.
        val results = doc.select("li.b_algo").ifEmpty { doc.select("#b_results > li, .b_algoheader") }
        for (li in results) {
            // Bing wraps the <h2> title inside the result anchor: <a href><h2>title</h2></a>.
            val a = li.selectFirst("a:has(h2)") ?: li.selectFirst("h2 a[href]")
                ?: li.selectFirst("a[href^=http]") ?: continue
            val url = a.absUrl("href")
            if (!url.startsWith("http") || url.contains("bing.com") || !seen.add(url)) continue
            val title = (li.selectFirst("h2")?.text() ?: a.text()).trim().ifBlank { url }
            val snippet = li.selectFirst(".b_caption p, p.b_lineclamp2, p.b_lineclamp3, .b_caption")
                ?.text()?.trim().orEmpty()
            out.add(SearchHit(title.take(120), url, snippet.take(300)))
            if (out.size >= 10) break
        }
        return out
    }

    private fun parseDdg(html: String?): List<SearchHit> {
        if (html == null) return emptyList()
        val doc = Jsoup.parse(html)
        doc.select("script, style").remove()

        val anchors = doc.select("a.result-link, a.result__a, .result__title a, h2 a, .result__url")
            .ifEmpty { doc.select("a[href*=uddg=]") }
        val snippets = doc.select(".result-snippet, .result__snippet, td.result-snippet")

        val out = ArrayList<SearchHit>()
        val seen = HashSet<String>()
        anchors.forEachIndexed { i, a ->
            val target = cleanTarget(a.absUrl("href").ifBlank { a.attr("href") })
            if (!target.startsWith("http") || !seen.add(target)) return@forEachIndexed
            val title = a.text().trim().ifBlank { target }
            val snippet = snippets.getOrNull(out.size)?.text()?.trim().orEmpty()
            out.add(SearchHit(title.take(120), target, snippet.take(300)))
            if (out.size >= 10) return out
        }
        return out
    }

    /** Turn a DuckDuckGo redirect (…/l/?uddg=<encoded real url>) into the real target URL. */
    private fun cleanTarget(href: String): String {
        val marker = "uddg="
        val idx = href.indexOf(marker)
        if (idx >= 0) {
            val enc = href.substring(idx + marker.length).substringBefore("&")
            return runCatching { URLDecoder.decode(enc, "UTF-8") }.getOrDefault(href)
        }
        if (href.startsWith("//")) return "https:$href"
        return href
    }

    // ------------------------------------------------------------------

    private fun httpGet(url: String): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        client.newCall(request).execute().use { resp -> resp.body?.string() }
    }.getOrNull()

    /** GET returning parsed body only for a 2xx that isn't an anti-bot interstitial. */
    private fun httpGetJson(url: String, bearer: String? = null): String? = runCatching {
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", "VibeCoder/1.0")
            .header("Accept", "application/vnd.github+json, application/json")
        if (!bearer.isNullOrBlank()) b.header("Authorization", "Bearer $bearer")
        client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }.getOrNull()

    /**
     * Search engines increasingly answer scrapers with a JS/captcha interstitial that still
     * carries HTTP 200. Treating that as "zero results" is dangerous here: the model then
     * reports the subject doesn't exist. Detect it so it can be reported as a blocked engine.
     */
    private fun isChallengePage(html: String?): Boolean {
        if (html == null) return true
        if (html.length < 60_000 && Regex("(?i)(captcha|are you a robot|unusual traffic|" +
                "challenge-platform|cf-browser-verification|enable JavaScript to continue)")
                .containsMatchIn(html)) return true
        return false
    }

    // ------------------------------------------------------------------
    // GitHub repository search — unauthenticated works, and it is by far the best
    // source for developer-specific names that general engines rank poorly.
    // ------------------------------------------------------------------

    private fun githubRepos(query: String, limit: Int = 4): List<SearchHit> {
        val q = URLEncoder.encode(query, "UTF-8")
        val body = httpGetJson(
            "https://api.github.com/search/repositories?q=$q&sort=stars&per_page=$limit",
            githubToken,
        ) ?: return emptyList()
        return runCatching {
            val root = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .parseToJsonElement(body).jsonObject
            val items = root["items"]?.jsonArray ?: return emptyList()
            items.mapNotNull { el ->
                val o = el.jsonObject
                val full = o["full_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = o["html_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val desc = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val stars = o["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0
                val lang = o["language"]?.jsonPrimitive?.contentOrNull.orEmpty()
                SearchHit(
                    title = "GitHub: $full" + if (lang.isNotBlank()) " ($lang)" else "",
                    url = url,
                    snippet = (if (desc.isNotBlank()) "$desc " else "") + "★$stars",
                )
            }
        }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------------
    // Wikipedia — a JSON API that never serves a bot challenge, so it is the
    // last line of defence when every scraped engine is blocked.
    // ------------------------------------------------------------------

    private fun wikipedia(query: String, limit: Int = 3): List<SearchHit> {
        val q = URLEncoder.encode(query, "UTF-8")
        val body = httpGetJson(
            "https://en.wikipedia.org/w/api.php?action=opensearch&search=$q&limit=$limit&format=json"
        ) ?: return emptyList()
        return runCatching {
            val arr = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .parseToJsonElement(body).jsonArray
            val titles = arr[1].jsonArray.map { it.jsonPrimitive.content }
            val descs = arr[2].jsonArray.map { it.jsonPrimitive.content }
            val urls = arr[3].jsonArray.map { it.jsonPrimitive.content }
            titles.indices.map { i ->
                SearchHit(
                    title = "Wikipedia: ${titles[i]}",
                    url = urls.getOrElse(i) { "" },
                    snippet = descs.getOrElse(i) { "" },
                )
            }.filter { it.url.isNotBlank() }
        }.getOrDefault(emptyList())
    }
}
