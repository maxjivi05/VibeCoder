package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.word

class CloneRepository(private val clone: suspend (String) -> Result<String>) : AgentTool {
    override val name = "clone_github_repository"
    override val description = "Clone a git repository and open it as the active project."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf("repoUrl" to ToolProperty("string", "owner/name or an https URL")),
        required = listOf("repoUrl"),
    )
    override val timeoutSeconds = 900L

    override suspend fun execute(args: ToolArgs): ToolResult {
        val url = args.word("repoUrl", "url", "repo") ?: return ToolResult.Error("Missing required arg: repoUrl")
        return clone(url).fold(
            onSuccess = { ToolResult.Success("Cloned and opened $it") },
            onFailure = { ToolResult.Error(it.message ?: "Clone failed") },
        )
    }
}
