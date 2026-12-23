package com.coding.assistant.agent.tools

import com.coding.assistant.ui.components.Markdown
import com.coding.assistant.ui.components.MarkdownBlock
import com.coding.assistant.ui.components.MarkdownSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class WebParsingTest {
    @Test
    fun `bing redirect links are decoded`() {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString("https://kotlinlang.org/docs".toByteArray())
        assertEquals("https://kotlinlang.org/docs", SearchEngines.bingTarget("https://www.bing.com/ck/a?p=1&u=a1$encoded&ntb=1"))
        assertNull(SearchEngines.bingTarget("https://www.bing.com/images"))
    }

    @Test
    fun `duckduckgo results are unwrapped`() {
        val html = """<div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fa.dev%2Fx&rut=1">T</a>
            <a class="result__snippet">S</a></div>"""
        assertEquals(SearchHit("T", "https://a.dev/x", "S"), SearchEngines.parseDuckDuckGo(html).single())
    }

    @Test
    fun `page reader keeps code formatting`() {
        val page = PageReader.read("<html><title>T</title><body><article><p>Intro</p><pre>a {\n  b\n}</pre></article></body></html>", "https://a.dev/", 5)
        assertEquals("T", page.title)
        assertTrue(page.text.contains("a {\n  b\n}"))
    }

    @Test
    fun `markdown blocks and an unfinished fence`() {
        val blocks = Markdown.parse("# Title\ntext\n- one\n  - two\n```kotlin\nval a = 1\n\nval b")
        assertEquals(MarkdownBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MarkdownBlock.Paragraph("text"), blocks[1])
        assertEquals(MarkdownBlock.Item(1, "•", "two"), blocks[3])
        assertEquals(MarkdownBlock.Code("kotlin", "val a = 1\n\nval b"), blocks[4])
    }

    @Test
    fun `inline markup leaves code and identifiers alone`() {
        assertEquals(
            listOf(MarkdownSpan.Plain("use "), MarkdownSpan.Code("a*b*c"), MarkdownSpan.Plain(" and "), MarkdownSpan.Bold("x")),
            Markdown.spans("use `a*b*c` and **x**"),
        )
        assertEquals(listOf(MarkdownSpan.Plain("2 * 3 * 4")), Markdown.spans("2 * 3 * 4"))
        assertEquals("https://a.dev", (Markdown.spans("[a](https://a.dev)").single() as MarkdownSpan.Link).url)
    }
}
