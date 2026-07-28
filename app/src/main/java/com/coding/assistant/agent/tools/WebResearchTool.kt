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

/** One search result, from any source. */
internal data class SearchHit(val title: String, val url: String, val snippet: String)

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
                buildString {
                    append("No matching results for \"$query\" from: ${sweep.tried.joinToString(", ")}. ")
                    append("The search ran but nothing matched — say exactly that. Do NOT state that ")
                    append("\"$query\" does not exist; it may be private, internal, or very new. ")
                    append("Consider searching the user's workspace with grep, or asking for context.")
                    if (sweep.weak.isNotEmpty()) {
                        appendLine()
                        appendLine()
                        appendLine("The engines returned these, but they do NOT match the query and are")
                        appendLine("almost certainly about something else. Do not answer from them:")
                        sweep.weak.forEach { appendLine("  - ${it.title} (${it.url})") }
                    }
                }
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

    /** Results handed to the model. More than this just burns context on weaker hits. */
    private val MAX_RESULTS = 8

    /**
     * Outcome of a search sweep. [hits] are results that genuinely match the query; [weak]
     * are near-misses kept separate so they can be labelled rather than read as answers.
     */
    private data class SweepResult(
        val hits: List<SearchHit>,
        val weak: List<SearchHit>,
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

        val ranked = SearchRanker.rank(query, dropFiller(hits.values.toList()))
        return SweepResult(
            hits = ranked.filter { it.second > 0 }.take(MAX_RESULTS).map { it.first },
            weak = ranked.filter { it.second <= 0 }.take(3).map { it.first },
            tried = tried,
            blocked = blocked,
        )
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

/**
 * Relevance ranking for search results, kept separate from network I/O so it can be
 * unit-tested offline — this is the logic that decides what the model reads first.
 */
internal object SearchRanker {
    // Words that carry no matching signal, so they shouldn't count toward coverage.
    private val stopWords = setOf(
        "what", "whats", "who", "why", "how", "when", "where", "which", "the", "a", "an",
        "is", "are", "was", "were", "does", "do", "did", "for", "of", "to", "in", "on",
        "and", "or", "vs", "with", "about", "can", "should", "it", "its", "this", "that",
    )

    /**
     * Order results by how well they actually match the query.
     *
     * Web indexes stem and fuzzy-match aggressively: searching "WinNative" returned nine
     * pages about "Winnats Pass" (a hill in Derbyshire) ahead of the GitHub project of that
     * exact name. Results were previously emitted in engine order, so the model read nine
     * irrelevant hits first and concluded the term was unrelated to anything. Hits that
     * don't contain any meaningful query token are demoted, and dropped entirely when
     * genuine matches exist.
     */
    fun rank(query: String, hits: List<SearchHit>): List<Pair<SearchHit, Int>> {
        if (hits.isEmpty()) return emptyList()
        val raw = query.lowercase().trim()
        val tokens = raw.split(Regex("[^a-z0-9.+#]+"))
            .filter { it.length >= 3 && it !in stopWords }
        // Score against the CONTENT of the question, not its wording. Matching the literal
        // "what is llama.cpp" rewarded SEO posts titled with the question and pushed the
        // official llama.cpp repository down to third place.
        val phrase = tokens.joinToString(" ").ifBlank { raw }
        val squashed = phrase.replace(Regex("[^a-z0-9]"), "")
        // Match whole words only. Substring matching let "not", "real" and "thing" all
        // "match" inside the single word "notrealthings", scoring an unrelated YouTube
        // channel as a 60%-coverage hit for a nonsense query.
        val tokenPatterns = tokens.map { Regex("""\b${Regex.escape(it)}\b""") }

        fun score(h: SearchHit): Int {
            val title = h.title.lowercase()
            val url = h.url.lowercase()
            val urlSquashed = url.replace(Regex("[^a-z0-9]"), "")
            val snippet = h.snippet.lowercase()
            var s = 0

            if (title.contains(phrase)) s += 100
            if (squashed.length >= 4 && urlSquashed.contains(squashed)) s += 80
            if (snippet.contains(phrase)) s += 30
            // The thing literally NAMED the query beats things merely mentioning it: a repo
            // called "WinNative" should outrank a sibling repo from the same org that simply
            // has more stars.
            val slug = url.trimEnd('/').substringAfterLast('/').replace(Regex("[^a-z0-9]"), "")
            if (squashed.length >= 4 && slug == squashed) s += 60

            if (tokens.isNotEmpty()) {
                val haystack = "$title $url $snippet"
                val present = tokenPatterns.count { it.containsMatchIn(haystack) }
                val coverage = present.toDouble() / tokens.size
                s += (40.0 * coverage).toInt()
                // Matching only a stray common word ("not", "real") is not a match. Anything
                // below half the query's meaningful tokens is a stemmed near-miss, and must
                // not be presented to the model as an answer.
                if (coverage < 0.5 && !title.contains(phrase)) s -= 100
            }

            // Source priors: GitHub is authoritative for developer names that general
            // indexes rank poorly; Wikipedia is a reliable definition for general terms.
            if (url.contains("github.com")) s += 25
            if (url.contains("wikipedia.org")) s += 10
            // Official docs / package registries beat blog reposts.
            if (Regex("(docs?\\.|developer\\.|\\.dev/|readthedocs|npmjs\\.com|crates\\.io|pypi\\.org)")
                    .containsMatchIn(url)) s += 15
            return s
        }

        return hits.map { it to score(it) }.sortedByDescending { it.second }
    }


}
