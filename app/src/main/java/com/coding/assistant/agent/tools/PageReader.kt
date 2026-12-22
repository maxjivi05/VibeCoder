package com.coding.assistant.agent.tools

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI

internal object PageReader {
    data class Content(val title: String, val text: String, val links: Map<String, String>)

    private val blocks = setOf(
        "p", "div", "section", "article", "header", "footer", "ul", "ol", "table", "blockquote", "dl", "dt", "dd", "figure",
    )
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private const val NOISE = "script, style, noscript, svg, iframe, nav, form, button, template, [aria-hidden=true]"
    private const val MAIN = "main, article, [role=main], #content, .content, .post, .article-body"

    private val junkUrl = Regex(
        """(Special:|/w/index\.php|action=edit|action=history|oldid=|&returnto=|/login|/signin|/signup|/register|""" +
            """/wiki/(Help|Wikipedia|Portal|Template|Category|File|Talk):)""",
        RegexOption.IGNORE_CASE,
    )
    private val junkHost = Regex(
        """(^|\.)(google|bing|yahoo|duckduckgo|mojeek|baidu|yandex|facebook|twitter|x|instagram|linkedin|pinterest|t)\.(com|co)$|^(accounts|login)\.""",
        RegexOption.IGNORE_CASE,
    )

    fun read(html: String, url: String, maxLinks: Int): Content {
        val doc = Jsoup.parse(html, url)
        val links = LinkedHashMap<String, String>()
        val main = doc.select(MAIN).maxByOrNull { it.text().length }?.takeIf { it.text().length > 200 } ?: doc.body()
        collectLinks(main, url, maxLinks, links)
        collectLinks(doc, url, maxLinks, links)
        main.select(NOISE).remove()
        val out = StringBuilder()
        render(main, out)
        val text = out.toString().replace(Regex("[ \\t]+\n"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()
        return Content(doc.title(), text, links)
    }

    private fun render(node: Node, out: StringBuilder) {
        for (child in node.childNodes()) {
            when {
                child is TextNode -> appendText(child.text(), out)
                child !is Element -> Unit
                child.normalName() == "pre" -> out.newBlock().append("```\n").append(child.wholeText().trim('\n')).append("\n```\n")
                child.normalName() == "code" -> appendText("`${child.text()}`", out)
                child.normalName() == "br" -> out.append('\n')
                child.normalName() in headings -> {
                    out.newBlock().append("#".repeat(child.normalName()[1].digitToInt())).append(' ').append(child.text()).append("\n\n")
                }
                child.normalName() == "li" -> {
                    out.newLine().append("- ")
                    render(child, out)
                    out.newLine()
                }
                child.normalName() == "tr" -> out.newLine().append(child.children().joinToString(" | ") { it.text() }).append('\n')
                child.normalName() in blocks -> {
                    out.newLine()
                    render(child, out)
                    out.newLine()
                    if (child.normalName() == "p") out.append('\n')
                }
                else -> render(child, out)
            }
        }
    }

    private fun appendText(text: String, out: StringBuilder) {
        if (text.isBlank() && (out.isEmpty() || out.last().isWhitespace())) return
        out.append(if (out.isEmpty() || out.last() == '\n') text.trimStart() else text)
    }

    private fun StringBuilder.newLine(): StringBuilder = apply { if (isNotEmpty() && last() != '\n') append('\n') }

    private fun StringBuilder.newBlock(): StringBuilder = newLine().append('\n')

    private fun collectLinks(scope: Element, baseUrl: String, limit: Int, into: MutableMap<String, String>) {
        val base = baseUrl.substringBefore('#')
        for (a in scope.select("a[href]")) {
            if (into.size >= limit) return
            val href = a.absUrl("href").substringBefore('#')
            if (!href.startsWith("http") || href == base || href in into || junkUrl.containsMatchIn(href)) continue
            val host = runCatching { URI(href).host }.getOrNull() ?: continue
            if (junkHost.containsMatchIn(host)) continue
            val label = a.text().trim().ifBlank { a.attr("title").trim() }
            if (label.length >= 3) into[href] = label.take(80)
        }
    }
}
