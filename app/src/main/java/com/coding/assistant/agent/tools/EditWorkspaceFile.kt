package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.DiffBuilder
import com.coding.assistant.agent.EditPlanner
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
import java.io.IOException

class EditWorkspaceFile(private val workspace: ToolWorkspace) : AgentTool {
    override val name = "edit_workspace_file"
    override val description =
        "Change part of an existing file by replacing exact text. Copy findText from the file."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty("string", "Path relative to the project, or absolute"),
            "findText" to ToolProperty("string", "Exact existing lines to replace"),
            "replaceText" to ToolProperty("string", "The new lines"),
            "replaceAll" to ToolProperty("boolean", "Replace every match"),
        ),
        required = listOf("filePath", "findText", "replaceText"),
    )

    private class Planned(val path: String, val before: String, val after: String, val matches: Int)

    private fun plan(args: ToolArgs): Result<Planned> = runCatching {
        val path = args.word("filePath") ?: throw IOException("Missing required arg: filePath")
        val find = args.text("findText", "findRegex") ?: throw IOException("Missing required arg: findText")
        val replacement = args.text("replaceText", "replaceString")
            ?: throw IOException("Missing required arg: replaceText")
        if (!workspace.files.exists(path)) throw IOException("$path does not exist. Use write_file to create it.")
        val before = workspace.files.readText(path).getOrThrow()
        val edit = EditPlanner.plan(before, find, replacement, args.flag("replaceAll"), asPattern = "findRegex" in args).getOrThrow()
        Planned(path, before, edit.content, edit.matches)
    }

    override suspend fun review(args: ToolArgs): ApprovalRequest? = withContext(Dispatchers.IO) {
        plan(args).getOrNull()?.takeUnless { workspace.isOwnNewFile(it.path) }?.let {
            ApprovalRequest(
                ApprovalRequest.Kind.EDIT,
                it.path,
                DiffBuilder.build(it.path, it.before, it.after),
                mandatory = !workspace.isInsideProject(it.path),
            )
        }
    }

    override suspend fun execute(args: ToolArgs): ToolResult = withContext(Dispatchers.IO) {
        val edit = plan(args).getOrElse { return@withContext ToolResult.Error("Edit failed: ${it.message}") }
        workspace.write(edit.path, edit.after).fold(
            onSuccess = {
                val diff = DiffBuilder.build(edit.path, edit.before, edit.after)
                val places = if (edit.matches > 1) " in ${edit.matches} places" else ""
                ToolResult.Success("Edited ${edit.path}$places (+${diff.added} -${diff.removed} lines)")
            },
            onFailure = { ToolResult.Error("Edit failed: ${it.message}") },
        )
    }
}
