package com.coding.assistant.agent.tools

import com.coding.assistant.net.Web
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

internal class SearchEngines(private val web: Web, private val githubToken: () -> String?) {
    class Blocked : IOException("blocked by an anti-bot check")

    val all: Map<String, suspend (String) -> List<SearchHit>> = linkedMapOf(
        "Bing" to { q -> parseBing(html("https://www.bing.com/search?q=${encode(q)}&setlang=en")) },
        "DuckDuckGo" to { q -> parseDuckDuckGo(html("https://html.duckduckgo.com/html/?q=${encode(q)}")) },
        "Mojeek" to { q -> parseMojeek(html("https://www.mojeek.com/search?q=${encode(q)}")) },
        "GitHub" to ::github,
        "Stack Overflow" to ::stackOverflow,
        "Wikipedia" to ::wikipedia,
    )

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    private suspend fun html(url: String): String {
        val page = web.fetch(url, agent = BROWSER_AGENT)
        if (page.code != 200 || isChallenge(page.body)) throw Blocked()
        return page.body
    }

    private suspend fun json(url: String, bearer: String? = null): JsonElement {
        val page = web.fetch(url, accept = "application/json", bearer = bearer)
        if (page.code != 200) throw IOException("HTTP ${page.code}")
        return Web.json.parseToJsonElement(page.body)
    }

    private suspend fun github(query: String): List<SearchHit> =
        items(json("https://api.github.com/search/repositories?q=${encode(query)}&per_page=4", githubToken())).map {
            val language = it.str("language").let { l -> if (l.isBlank()) "" else " ($l)" }
            SearchHit(
                "GitHub: ${it.str("full_name")}$language", it.str("html_url"),
                "${it.str("description").take(240)} ★${it.str("stargazers_count")}".trim(),
            )
        }

    private suspend fun stackOverflow(query: String): List<SearchHit> = items(
        json(
            "https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=relevance&site=stackoverflow" +
                "&pagesize=5&q=${encode(query)}",
        ),
    ).map {
        val answers = "${it.str("answer_count")} answers, score ${it.str("score")}"
        val accepted = if (it.str("accepted_answer_id").isNotBlank()) ", accepted answer" else ""
        SearchHit("Stack Overflow: ${Parser.unescapeEntities(it.str("title"), false)}", it.str("link"), answers + accepted)
    }

    private suspend fun wikipedia(query: String): List<SearchHit> {
        val reply = json(
            "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch=${encode(query)}",
        ) as JsonObject
        val hits = (reply["query"] as? JsonObject)?.get("search") as? JsonArray
        return hits.orEmpty().filterIsInstance<JsonObject>().map {
            val title = it.str("title")
            SearchHit(
                "Wikipedia: $title",
                "https://en.wikipedia.org/wiki/" + encode(title.replace(' ', '_')),
                Jsoup.parse(it.str("snippet")).text(),
            )
        }
    }

    private fun items(reply: JsonElement): List<JsonObject> =
        ((reply as? JsonObject)?.get("items") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    companion object {
        private const val BROWSER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MAX_HITS = 10
        private val challenge = Regex(
            "(?i)(captcha|are you a robot|unusual traffic|challenge-platform|cf-browser-verification|anomaly-modal|" +
                "enable JavaScript to continue)",
        )

        fun isChallenge(html: String): Boolean = html.length < 60_000 && challenge.containsMatchIn(html)

        fun parseBing(html: String): List<SearchHit> =
            Jsoup.parse(html, "https://www.bing.com/").select("li.b_algo").mapNotNull { item ->
                val link = item.selectFirst("h2 a[href]") ?: item.selectFirst("a[href]:has(h2)") ?: return@mapNotNull null
                val url = bingTarget(link.absUrl("href")) ?: return@mapNotNull null
                val title = item.selectFirst("h2")?.text().orEmpty().ifBlank { url }
                hit(title, url, item.selectFirst(".b_caption p, p[class^=b_lineclamp], .b_caption")?.text())
            }.distinctBy { it.url }.take(MAX_HITS)

        fun bingTarget(href: String): String? {
            if (!href.startsWith("http")) return null
            if (!href.contains("bing.com/ck/")) return href.takeUnless { it.contains("bing.com/") }
            val encoded = Regex("""[?&]u=a1([^&]+)""").find(href)?.groupValues?.get(1) ?: return null
            return runCatching { String(Base64.getUrlDecoder().decode(encoded.trimEnd('=')), Charsets.UTF_8) }
                .getOrNull()?.takeIf { it.startsWith("http") }
        }

        fun parseDuckDuckGo(html: String): List<SearchHit> =
            Jsoup.parse(html, "https://duckduckgo.com/").select(".result:not(.result--ad)").mapNotNull { item ->
                val link = item.selectFirst("a.result__a[href]") ?: return@mapNotNull null
                val url = duckDuckGoTarget(link.absUrl("href")) ?: return@mapNotNull null
                hit(link.text(), url, item.selectFirst(".result__snippet")?.text())
            }.distinctBy { it.url }.take(MAX_HITS)

        private fun duckDuckGoTarget(href: String): String? {
            val encoded = Regex("""[?&]uddg=([^&]+)""").find(href)?.groupValues?.get(1)
            val url = if (encoded != null) URLDecoder.decode(encoded, "UTF-8") else href
            return url.takeIf { it.startsWith("http") && !it.contains("duckduckgo.com/") }
        }

        fun parseMojeek(html: String): List<SearchHit> =
            Jsoup.parse(html, "https://www.mojeek.com/").select("a.title[href]").mapNotNull { link ->
                val url = link.absUrl("href").takeIf { it.startsWith("http") && "mojeek.com" !in it } ?: return@mapNotNull null
                hit(link.text(), url, link.parents().firstOrNull { it.normalName() == "li" }?.selectFirst("p.s")?.text())
            }.distinctBy { it.url }.take(MAX_HITS)

        private fun hit(title: String, url: String, snippet: String?) =
            SearchHit(title.trim().take(120).ifBlank { url }, url, snippet.orEmpty().trim().take(300))
    }
}
