package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.WorkspaceFiles
import com.coding.assistant.agent.int
import com.coding.assistant.agent.word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ReadFile(private val workspace: ToolWorkspace) : AgentTool {
    override val name = "read_file"
    override val description =
        "Read a text file. Long files come back in parts; pass startLine to continue."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty("string", "Path relative to the project, or absolute"),
            "startLine" to ToolProperty("integer", "First line to return, starting at 1"),
            "lineCount" to ToolProperty("integer", "How many lines to return"),
        ),
        required = listOf("filePath"),
    )

    override suspend fun execute(args: ToolArgs): ToolResult = withContext(Dispatchers.IO) {
        val path = args.word("filePath") ?: return@withContext ToolResult.Error("Missing required arg: filePath")
        val read = workspace.files.readTextLimited(path, WorkspaceFiles.MAX_EDITABLE_BYTES)
            .getOrElse { return@withContext ToolResult.Error(it.message ?: "Cannot read $path") }
        val lines = read.text.lines()
        val from = (args.int("startLine") ?: 1).coerceAtLeast(1)
        if (from > lines.size) return@withContext ToolResult.Error("$path has only ${lines.size} lines${if (read.truncated) " that can be read$CUT" else ""}")
        val wanted = (args.int("lineCount") ?: Int.MAX_VALUE).coerceAtLeast(1)
        ToolResult.Success(slice(path, lines, from, wanted) + if (read.truncated) CUT else "")
    }

    private fun slice(path: String, lines: List<String>, from: Int, wanted: Int): String {
        val full = (workspace.resultLimit - HEADER_ROOM).coerceAtLeast(500)
        val whole = lines.asSequence().drop(from - 1).take(wanted).sumOf { it.length + 1 } <= full
        val limit = if (whole) full else full - full / OUTLINE_SHARE
        val body = StringBuilder()
        var next = from
        while (next <= lines.size && next - from < wanted) {
            val line = lines[next - 1]
            if (body.length + line.length + 1 > limit) {
                if (body.isEmpty()) {
                    body.append(line.take(limit)).append(" ...(line cut)\n")
                    next++
                }
                break
            }
            body.append(line).append('\n')
            next++
        }
        val more = if (next <= lines.size) "\n(${lines.size - next + 1} more lines; continue with startLine $next)" else ""
        val rest = if (whole) "" else outline(lines, next, full / OUTLINE_SHARE)
        return "$path, lines $from-${next - 1} of ${lines.size}. The text starts on the next line:\n${body.toString().removeSuffix("\n")}$more$rest"
    }

    private fun outline(lines: List<String>, from: Int, room: Int): String {
        val out = StringBuilder()
        for (number in from..lines.size) {
            val line = lines[number - 1]
            if (!definition.containsMatchIn(line)) continue
            val entry = "\n$number: ${line.trim().take(OUTLINE_LINE)}"
            if (out.length + entry.length > room - OUTLINE_TITLE.length) break
            out.append(entry)
        }
        return if (out.isEmpty()) "" else "$OUTLINE_TITLE$out"
    }

    private companion object {
        const val HEADER_ROOM = 200
        const val CUT = "\n(the file is larger; only its first ${WorkspaceFiles.MAX_EDITABLE_BYTES / 1024 / 1024} MB can be read here)"
        const val OUTLINE_SHARE = 6
        const val OUTLINE_LINE = 90
        const val OUTLINE_TITLE = "\nDefined further down:"
        val definition = Regex(
            """^\s{0,8}(?:(?:export|default|public|private|protected|internal|static|final|abstract|open|override|suspend|""" +
                """async|pub|data|sealed|virtual|inline)\s+)*(?:class|interface|object|enum|struct|trait|impl|def|fun|func|fn|""" +
                """function)\s+[\w<(]|^#{1,4}\s\w""",
        )
    }
}
