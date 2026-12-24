package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.CutOffWrite
import com.coding.assistant.agent.DiffBuilder
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.flag
import com.coding.assistant.agent.text
import com.coding.assistant.agent.word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class WriteFile(private val workspace: ToolWorkspace) : AgentTool {
    @Volatile private var unfinished: String? = null

    override val name = "write_file"
    override val description = "Create a file, or replace a whole file, with the complete content. Only when the user wants a file. " +
        "Write a long file in parts of up to 300 lines: the first part, then the next parts with append."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty("string", "Path relative to the project, or absolute"),
            "content" to ToolProperty("string", "The complete file content, or the next part of it"),
            "append" to ToolProperty("boolean", "True to add the content at the end of the file"),
        ),
        required = listOf("filePath", "content"),
    )

    override suspend fun review(args: ToolArgs): ApprovalRequest? = withContext(Dispatchers.IO) {
        val path = args.word("filePath") ?: return@withContext null
        val part = args.text("content") ?: return@withContext null
        if (isPlaceholder(part)) return@withContext null
        val outside = !workspace.isInsideProject(path)
        val exists = runCatching { workspace.files.exists(path) }.getOrDefault(false)
        if (!outside && (!exists || workspace.isOwnNewFile(path))) return@withContext null
        val before = if (exists) workspace.files.readText(path).getOrDefault("") else ""
        val content = if (continues(args, path, before, part)) joined(before, part) else part
        if (exists && before == content) return@withContext null
        ApprovalRequest(
            ApprovalRequest.Kind.EDIT, path, DiffBuilder.build(path, before, content), mandatory = outside,
        )
    }

    override suspend fun execute(args: ToolArgs): ToolResult = withContext(Dispatchers.IO) {
        val path = args.word("filePath") ?: return@withContext ToolResult.Error("Missing required arg: filePath")
        val content = args.text("content") ?: return@withContext ToolResult.Error("Missing required arg: content")
        if (isPlaceholder(content)) {
            return@withContext ToolResult.Error(
                "Refused to write placeholder content to $path. Send the complete, real file content.",
            )
        }
        val before = if (!workspace.files.exists(path)) "" else if (!args.flag("append") && path != unfinished) "" else {
            workspace.files.readText(path).getOrElse { return@withContext ToolResult.Error("Write failed: ${it.message}") }
        }
        val whole = if (continues(args, path, before, content)) joined(before, content) else content
        val lines = whole.trimEnd('\n').lines()
        workspace.write(path, whole).fold(
            onSuccess = {
                unfinished = path.takeIf { args.flag(CutOffWrite.FLAG) }
                if (args.flag(CutOffWrite.FLAG)) ToolResult.Success(
                    "Your reply was too long, so only the first ${lines.size} lines of $path were saved. The file now ends with:\n" +
                        "${lines.takeLast(SHOWN_END).joinToString("\n")}\nCall write_file now with append true and only the lines that come next.",
                ) else ToolResult.Success("Wrote $path (${lines.size} lines)")
            },
            onFailure = { ToolResult.Error("Write failed: ${it.message}") },
        )
    }

    private fun continues(args: ToolArgs, path: String, before: String, part: String): Boolean =
        args.flag("append") || path == unfinished && firstLine(before) != firstLine(part)

    private fun firstLine(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()

    private fun joined(before: String, part: String) = if (before.isEmpty() || before.endsWith("\n")) before + part else "$before\n$part"

    private fun isPlaceholder(content: String): Boolean = placeholder.matches(content.trim())

    private companion object {
        const val SHOWN_END = 4
        val placeholder = Regex(
            """\.\.\.|<!--\s*(?:content|to be|placeholder|\.\.\.|todo|fill|generated)[^>]*-->|""" +
                """/\*\s*\.\.\.\s*\*/|(?://|#)\s*\.\.\.|(?:content(?: goes)? here|placeholder|todo)\.?""",
            RegexOption.IGNORE_CASE,
        )
    }
}
