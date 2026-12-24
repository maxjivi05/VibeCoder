package com.coding.assistant.agent.tools

object ShellSyntax {
    data class Segment(val connector: String, val text: String)

    private val compound = Regex("""(?:^|[;&|\n]\s*)(?:if|for|while|until|case|function|\{|\()""")

    private val redirect = Regex("""(?:\d|&)?(?:>>?|<)\s*(?:&\d|\S+)""")

    private val gitCommand = Regex(
        """(?:^|[;&|(`{"'\n])\s*(?:(?:\w+=\S*|-\S+|\d+\w?|sudo|env|command|builtin|exec|time|timeout|nohup|xargs|then|do|else|if|while|until|!)\s+){0,12}""" +
            """(?:[^\s;&|(`{"']*/)?(?:git|gh)(?=$|[\s;&|)}`"'<>])""",
    )

    private val missing = Regex("""(?m)^(?:\S+: )*?([\w.+-]+): (?:inaccessible or )?not found$""")
    private val compilers = setOf("gcc", "g++", "cc", "clang", "clang++")

    fun missingToolHint(output: String): String? = when (val tool = missing.find(output)?.groupValues?.get(1)) {
        null -> null
        "git" -> "git is not installed in the shell. Use the git tool instead: it can show status, diff and log, and commit, pull and push."
        else -> "$tool is not installed. Run 'pkg install ${if (tool in compilers) "tcc" else tool}' once to add it, or check the work without it."
    }

    private val wrapper = Regex("""^(?:(?:sudo|time|nohup|command|exec|env|nice)|timeout\s+(?:-\S+\s+(?:\d+\w?\s+(?=\d))?)*\d+\w?|\w+=\S*)\s+""")

    fun unwrapped(command: String): String =
        generateSequence(command.trim()) { text -> wrapper.find(text)?.let { text.substring(it.range.last + 1) } }.last()

    fun runsGit(command: String): Boolean = gitCommand.containsMatchIn(command)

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
