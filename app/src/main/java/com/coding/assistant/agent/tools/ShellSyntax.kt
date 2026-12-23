package com.coding.assistant.agent.tools

object ShellSyntax {
    data class Segment(val connector: String, val text: String)

    private val compound = Regex("""(?:^|[;&|\n]\s*)(?:if|for|while|until|case|function|\{|\()""")

    private val redirect = Regex("""(?:\d|&)?(?:>>?|<)\s*(?:&\d|\S+)""")

    fun isCompound(command: String): Boolean = compound.containsMatchIn(command.trim()) || "<<" in command

    fun split(command: String): List<Segment> {
        val out = mutableListOf<Segment>()
        val current = StringBuilder()
        var connector = ""
        var quote: Char? = null
        var depth = 0
        var i = 0

        fun push(next: String) {
            val text = current.toString().trim()
            if (text.isNotEmpty()) out += Segment(connector, text)
            current.clear()
            connector = next
        }

        while (i < command.length) {
            val c = command[i]
            when {
                c == '\\' && quote != '\'' -> {
                    current.append(c)
                    if (i + 1 < command.length) current.append(command[++i])
                }
                quote != null -> {
                    current.append(c)
                    if (c == quote) quote = null
                }
                c == '\'' || c == '"' || c == '`' -> { quote = c; current.append(c) }
                c == '#' && (current.isEmpty() || current.last().isWhitespace()) -> {
                    while (i + 1 < command.length && command[i + 1] != '\n') i++
                }
                c == '(' -> { depth++; current.append(c) }
                c == ')' -> { depth--; current.append(c) }
                depth > 0 -> current.append(c)
                command.startsWith("&&", i) -> { push("&&"); i++ }
                command.startsWith("||", i) -> { push("||"); i++ }
                c == ';' || c == '\n' -> push(";")
                else -> current.append(c)
            }
            i++
        }
        push("")
        return out
    }

    fun withoutRedirects(segment: String): String = segment.substringBefore('|').replace(redirect, " ")

    fun words(segment: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var started = false
        var i = 0
        while (i < segment.length) {
            val c = segment[i]
            when {
                c == '\\' && quote != '\'' -> {
                    started = true
                    if (i + 1 < segment.length) current.append(segment[++i])
                }
                quote != null -> if (c == quote) quote = null else current.append(c)
                c == '\'' || c == '"' -> { quote = c; started = true }
                c.isWhitespace() -> {
                    if (started) out += current.toString()
                    current.clear()
                    started = false
                }
                else -> { current.append(c); started = true }
            }
            i++
        }
        if (started) out += current.toString()
        return out
    }

    fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"
}
