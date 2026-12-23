package com.coding.assistant.agent

import java.util.regex.Matcher

object EditPlanner {
    data class Edit(val content: String, val matches: Int)

    private const val HINT_LINES = 12
    private const val MIN_KNOWN = 12
    private const val ALREADY_MADE = "findText is not in the file, but replaceText already is. This change was made before; go on with the next one."

    fun plan(original: String, find: String, replacement: String, replaceAll: Boolean, asPattern: Boolean = false): Result<Edit> {
        if (find.isEmpty()) return fail("findText is empty. Copy the exact lines to replace from the file.")
        val crlf = original.contains("\r\n")
        val text = if (crlf) original.replace("\r\n", "\n") else original
        val target = find.replace("\r\n", "\n")
        val insert = replacement.replace("\r\n", "\n")

        val edit = literal(text, target, insert, replaceAll)
            ?: looseIndent(text, target, insert)
            ?: (if (asPattern) regex(text, target, insert, replaceAll) else null)
            ?: return fail(if (insert.length >= MIN_KNOWN && insert in text) ALREADY_MADE else "findText was not found. ${nearest(text, target)}")

        return edit.mapCatching {
            require(it.content != text) { "the replacement is identical to the existing text" }
            if (crlf) it.copy(content = it.content.replace("\n", "\r\n")) else it
        }
    }

    private fun literal(text: String, find: String, insert: String, all: Boolean): Result<Edit>? {
        val count = text.windowedCount(find)
        return when {
            count == 0 -> null
            count > 1 && !all -> fail(
                "findText matches $count places. Include more surrounding lines so it is unique, or set replaceAll to true.",
            )
            else -> Result.success(Edit(text.replace(find, insert), count))
        }
    }

    private fun looseIndent(text: String, find: String, insert: String): Result<Edit>? {
        val wanted = find.trim('\n').lines()
        if (wanted.all { it.isBlank() }) return null
        val lines = text.lines()
        val starts = (0..lines.size - wanted.size).filter { at ->
            wanted.indices.all { lines[at + it].trim() == wanted[it].trim() }
        }
        if (starts.size != 1) return null
        val at = starts.single()
        val pivot = wanted.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0)
        val given = indentOf(wanted[pivot])
        val actual = indentOf(lines[at + pivot])
        val body = insert.trim('\n').lines().map { line ->
            when {
                line.isBlank() -> line
                line.startsWith(given) -> actual + line.removePrefix(given)
                else -> actual + line.trimStart()
            }
        }
        val result = lines.take(at) + body + lines.drop(at + wanted.size)
        return Result.success(Edit(result.joinToString("\n"), 1))
    }

    private fun regex(text: String, find: String, insert: String, all: Boolean): Result<Edit>? {
        val pattern = runCatching { Regex(find, RegexOption.MULTILINE) }.getOrNull() ?: return null
        val found = runCatching { pattern.findAll(text).map { it.value.isEmpty() }.toList() }.getOrDefault(emptyList())
        if (found.isEmpty()) return null
        if (found.any { it }) return fail("the pattern can match empty text. Make it more specific.")
        val matches = found.size
        if (matches > 1 && !all) {
            return fail("findText matches $matches places as a pattern. Make it unique or set replaceAll to true.")
        }
        return Result.success(Edit(text.replace(pattern, Matcher.quoteReplacement(insert)), matches))
    }

    private fun nearest(text: String, find: String): String {
        val probe = find.lines().firstOrNull { it.isNotBlank() }?.trim() ?: return ""
        val lines = text.lines()
        val at = lines.indexOfFirst { it.trim() == probe }.takeIf { it >= 0 }
            ?: lines.indexOfFirst { probe.length >= 6 && it.contains(probe.take(24)) }.takeIf { it >= 0 }
            ?: return "Read the file again and copy the lines exactly."
        val from = maxOf(0, at - 2)
        return "The closest text starts at line ${at + 1}:\n" +
            lines.subList(from, minOf(lines.size, from + HINT_LINES)).joinToString("\n")
    }

    private fun indentOf(line: String): String = line.takeWhile { it == ' ' || it == '\t' }

    private fun String.windowedCount(needle: String): Int {
        var count = 0
        var at = indexOf(needle)
        while (at >= 0) {
            count++
            at = indexOf(needle, at + needle.length)
        }
        return count
    }

    private fun fail(message: String): Result<Edit> = Result.failure(IllegalArgumentException(message))
}
