package com.coding.assistant.agent.tools

import java.io.File

object ShellWrites {
    private val heredoc = Regex("""<<-?\s*(['"]?)(\w+)\1([^\n]*)\n[\s\S]*?(?:\n\s*\2(?=\s|$)|$)""")
    private val assignment = Regex("""\w+=.*""", RegexOption.DOT_MATCHES_ALL)
    private val wrappers = setOf(
        "sudo", "env", "command", "builtin", "busybox", "toybox", "time", "nohup", "exec", "then", "do", "else", "!", "{",
    )
    private val copies = setOf("cp", "ln", "install", "rsync", "mv")
    private val direct = setOf("tee", "touch", "mkdir", "rm", "rmdir", "truncate", "mv", "shred", "unlink")
    private val outputOption = mapOf(
        "curl" to Regex("-[a-zA-Z]*o|--output"),
        "wget" to Regex("-[a-zA-Z]*O|--output-document|-P"),
        "tar" to Regex("-C|--directory"),
        "unzip" to Regex("-d"),
    )

    fun targets(command: String, start: File, home: File): List<File> = Walk(start, home).run(command.replace(heredoc, "$3\n"))

    private class Walk(private var dir: File, private val home: File) {
        private val found = LinkedHashSet<File>()
        private val words = ArrayList<String>()
        private val word = StringBuilder()
        private var started = false
        private var redirect: Char? = null

        fun run(text: String): List<File> {
            var quote: Char? = null
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' && quote != '\'' -> if (i + 1 < text.length) add(text[++i])
                    quote != null -> if (c == quote) quote = null else add(c)
                    c == '\'' || c == '"' -> { quote = c; started = true }
                    c == '#' && !started -> {
                        while (i + 1 < text.length && text[i + 1] != '\n') i++
                    }
                    c == '>' || c == '<' -> {
                        if (word.isNotEmpty() && word.all(Char::isDigit)) dropWord() else endWord()
                        if (text.getOrNull(i + 1) == c) i++
                        redirect = c
                        if (text.getOrNull(i + 1) == '&') {
                            redirect = null
                            i++
                            while (text.getOrNull(i + 1)?.let { it.isDigit() || it == '-' } == true) i++
                        }
                    }
                    c in ";\n|&()`" -> endCommand()
                    c.isWhitespace() -> endWord()
                    else -> add(c)
                }
                i++
            }
            endCommand()
            return found.toList()
        }

        private fun add(c: Char) {
            word.append(c)
            started = true
        }

        private fun dropWord() {
            word.clear()
            started = false
        }

        private fun endWord() {
            if (!started) return
            val text = word.toString()
            dropWord()
            when (redirect) {
                '>' -> note(text)
                '<' -> Unit
                else -> words += text
            }
            redirect = null
        }

        private fun endCommand() {
            endWord()
            redirect = null
            val line = words.dropWhile { it in wrappers || assignment.matches(it) }
            words.clear()
            val name = line.firstOrNull()?.substringAfterLast('/') ?: return
            val rest = line.drop(1)
            val args = rest.filterNot { it.startsWith("-") }
            when {
                name == "cd" -> dir = resolve(args.firstOrNull() ?: "~") ?: dir
                name == "sed" || name == "perl" ->
                    if (rest.any { it.startsWith("-i") || it.startsWith("--in-place") || it.startsWith("-pi") }) args.drop(1).forEach(::note)
                name == "dd" -> rest.filter { it.startsWith("of=") }.forEach { note(it.removePrefix("of=")) }
                name in outputOption -> rest.zipWithNext { option, value -> if (outputOption.getValue(name).matches(option)) note(value) }
            }
            if (name in direct) args.forEach(::note)
            if (name in copies && args.size > 1) copyInto(args)
        }

        private fun copyInto(args: List<String>) {
            val target = resolve(args.last()) ?: return
            if (target.isDirectory) args.dropLast(1).forEach { found += File(target, File(it).name) } else found += target
        }

        private fun note(path: String) {
            resolve(path)?.takeUnless { it.path.startsWith("/dev/") }?.let { found += it }
        }

        private fun resolve(path: String): File? {
            val full = when {
                path == "~" || path == "\$HOME" -> home.path
                path.startsWith("~/") -> home.path + path.drop(1)
                else -> path.replace("\${HOME}", home.path).replace("\$HOME", home.path).replace("\$PWD", dir.path)
            }
            if (full.isEmpty() || '$' in full) return null
            return (if (full.startsWith("/")) File(full) else File(dir, full)).normalize()
        }
    }
}
