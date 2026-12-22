package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.flag
import com.coding.assistant.agent.word
import com.coding.assistant.workspace.FileIndexer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

class SearchWorkspace(private val workspace: ToolWorkspace) : AgentTool {
    override val name = "search_workspace"
    override val available: Boolean get() = workspace.project != null
    override val description =
        "Find text or file names inside the open project. It does not search the web. Returns path:line matches."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "query" to ToolProperty("string", "Text to find"),
            "path" to ToolProperty("string", "Only search this folder or file"),
            "regex" to ToolProperty("boolean", "Treat query as a regular expression"),
        ),
        required = listOf("query"),
    )

    override suspend fun execute(args: ToolArgs): ToolResult = withContext(Dispatchers.IO) {
        val query = args.word("query") ?: return@withContext ToolResult.Error("Missing required arg: query")
        val root = workspace.files.rootDir
            ?: return@withContext ToolResult.Error("This folder can only be read file by file; search is unavailable")
        val start = args.word("path")?.let { workspace.files.fileFor(it) } ?: root
        if (!start.exists()) return@withContext ToolResult.Error("Not found: ${args.word("path")}")
        val pattern = runCatching {
            if (args.flag("regex")) Regex(query, RegexOption.IGNORE_CASE)
            else Regex(Regex.escape(query), RegexOption.IGNORE_CASE)
        }.getOrElse { return@withContext ToolResult.Error("Invalid regular expression: ${it.message}") }

        val names = ArrayList<String>()
        val matches = ArrayList<String>()
        var scanned = 0
        for (file in FileIndexer.walk(start)) {
            ensureActive()
            if (scanned++ >= MAX_FILES || matches.size >= MAX_MATCHES) break
            val shown = if (file.startsWith(root)) file.relativeTo(root).path else file.path
            if (names.size < MAX_NAMES && pattern.containsMatchIn(shown)) names += shown
            if (file.length() in 1..MAX_FILE_BYTES) scan(file, shown, pattern, matches)
        }
        ToolResult.Success(report(query, names, matches))
    }

    private fun scan(file: File, shown: String, pattern: Regex, into: MutableList<String>) {
        runCatching {
            file.bufferedReader().useLines { lines ->
                var inFile = 0
                lines.forEachIndexed { i, line ->
                    if ('\u0000' in line || inFile >= MAX_PER_FILE || into.size >= MAX_MATCHES) return@useLines
                    if (pattern.containsMatchIn(line)) {
                        into += "$shown:${i + 1}: ${line.trim().take(MAX_LINE)}"
                        inFile++
                    }
                }
            }
        }
    }

    private fun report(query: String, names: List<String>, matches: List<String>): String {
        if (names.isEmpty() && matches.isEmpty()) return "No matches for \"$query\" in the project"
        return buildString {
            if (names.isNotEmpty()) {
                appendLine("File names:")
                names.forEach { appendLine("  $it") }
            }
            if (matches.isNotEmpty()) {
                appendLine("Matches (${matches.size}${if (matches.size >= MAX_MATCHES) "+, narrow the search" else ""}):")
                matches.forEach { appendLine(it) }
            }
        }.trimEnd()
    }

    private companion object {
        const val MAX_FILES = 20_000
        const val MAX_MATCHES = 60
        const val MAX_NAMES = 20
        const val MAX_PER_FILE = 8
        const val MAX_LINE = 160
        const val MAX_FILE_BYTES = 2L * 1024 * 1024
    }
}
