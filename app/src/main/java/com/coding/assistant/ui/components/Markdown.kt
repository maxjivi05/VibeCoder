package com.coding.assistant.ui.components

sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Item(val depth: Int, val marker: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Code(val language: String, val text: String) : MarkdownBlock
    data object Rule : MarkdownBlock
}

sealed interface MarkdownSpan {
    val text: String

    data class Plain(override val text: String) : MarkdownSpan
    data class Bold(override val text: String) : MarkdownSpan
    data class Italic(override val text: String) : MarkdownSpan
    data class Code(override val text: String) : MarkdownSpan
    data class Link(override val text: String, val url: String) : MarkdownSpan
}

object Markdown {
    private val fence = Regex("""^\s*(```+(?=[^`]*$)|~~~+)\s*([\w+#.-]*).*$""")
    private val heading = Regex("""^\s{0,3}(#{1,6})\s+(.+?)\s*#*$""")
    private val item = Regex("""^(\s*)([-*+]|\d{1,3}[.)])\s+(.*)$""")
    private val rule = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")
    private val table = Regex("""^\s*\|.*\|\s*$""")
    private val inline = Regex(
        """(`+)(.+?)\1|\*\*(.+?)\*\*|(?<![\w*])\*([^*\s](?:[^*]*[^*\s])?)\*(?![\w*])|\[([^\]]+)]\((https?://[^)\s]+)\)|(https?://[^\s<>"'`)\]]+)""",
    )

    fun parse(text: String): List<MarkdownBlock> {
        val blocks = ArrayList<MarkdownBlock>()
        val paragraph = ArrayList<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) blocks += MarkdownBlock.Paragraph(paragraph.joinToString("\n"))
            paragraph.clear()
        }

        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val open = fence.find(line)
            if (open != null) {
                flush()
                val mark = open.groupValues[1]
                val body = ArrayList<String>()
                i++
                while (i < lines.size && !(lines[i].trim().startsWith(mark) && lines[i].trim().all { it == mark[0] })) body += lines[i++]
                blocks += MarkdownBlock.Code(open.groupValues[2], body.joinToString("\n"))
                i++
                continue
            }
            if (table.matches(line)) {
                flush()
                val rows = ArrayList<String>()
                while (i < lines.size && table.matches(lines[i])) rows += lines[i++].trim()
                blocks += MarkdownBlock.Code("", rows.joinToString("\n"))
                continue
            }
            val head = heading.find(line)
            val bullet = item.find(line)
            when {
                line.isBlank() -> flush()
                head != null -> {
                    flush()
                    blocks += MarkdownBlock.Heading(head.groupValues[1].length, head.groupValues[2])
                }
                rule.matches(line) -> {
                    flush()
                    blocks += MarkdownBlock.Rule
                }
                bullet != null -> {
                    flush()
                    val mark = bullet.groupValues[2]
                    blocks += MarkdownBlock.Item(
                        bullet.groupValues[1].replace("\t", "    ").length / 2,
                        if (mark[0].isDigit()) mark else "•",
                        bullet.groupValues[3],
                    )
                }
                line.trimStart().startsWith("> ") -> {
                    flush()
                    blocks += MarkdownBlock.Quote(line.trimStart().removePrefix("> "))
                }
                else -> paragraph += line.trimEnd()
            }
            i++
        }
        flush()
        return blocks
    }

    fun spans(text: String): List<MarkdownSpan> {
        val out = ArrayList<MarkdownSpan>()
        var from = 0
        for (match in inline.findAll(text)) {
            if (match.range.first > from) out += MarkdownSpan.Plain(text.substring(from, match.range.first))
            val (_, code, bold, italic, label, url, bare) = match.destructured
            out += when {
                code.isNotEmpty() -> MarkdownSpan.Code(code)
                bold.isNotEmpty() -> MarkdownSpan.Bold(bold)
                italic.isNotEmpty() -> MarkdownSpan.Italic(italic)
                label.isNotEmpty() -> MarkdownSpan.Link(label, url)
                else -> MarkdownSpan.Link(bare, bare.trimEnd('.', ',', ';', ':'))
            }
            from = match.range.last + 1
        }
        if (from < text.length) out += MarkdownSpan.Plain(text.substring(from))
        return out
    }
}
