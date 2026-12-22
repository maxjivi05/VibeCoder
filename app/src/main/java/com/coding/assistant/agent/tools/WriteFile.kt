package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.DiffBuilder
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.text
import com.coding.assistant.agent.word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class WriteFile(private val workspace: ToolWorkspace) : AgentTool {
    override val name = "write_file"
    override val description = "Create a file, or replace a whole file, with the complete content. Only when the user wants a file."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty("string", "Path relative to the project, or absolute"),
            "content" to ToolProperty("string", "The complete file content"),
        ),
        required = listOf("filePath", "content"),
    )

    override suspend fun review(args: ToolArgs): ApprovalRequest? = withContext(Dispatchers.IO) {
        val path = args.word("filePath") ?: return@withContext null
        val content = args.text("content") ?: return@withContext null
        if (isPlaceholder(content)) return@withContext null
        val outside = !workspace.isInsideProject(path)
        val exists = runCatching { workspace.files.exists(path) }.getOrDefault(false)
        if (!exists && !outside) return@withContext null
        val before = if (exists) workspace.files.readText(path).getOrDefault("") else ""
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
        workspace.write(path, content).fold(
            onSuccess = { ToolResult.Success("Wrote $path (${content.lines().size} lines)") },
            onFailure = { ToolResult.Error("Write failed: ${it.message}") },
        )
    }

    private fun isPlaceholder(content: String): Boolean = placeholder.matches(content.trim())

    private companion object {
        val placeholder = Regex(
            """\.\.\.|<!--\s*(?:content|to be|placeholder|\.\.\.|todo|fill|generated)[^>]*-->|""" +
                """/\*\s*\.\.\.\s*\*/|(?://|#)\s*\.\.\.|(?:content(?: goes)? here|placeholder|todo)\.?""",
            RegexOption.IGNORE_CASE,
        )
    }
}
