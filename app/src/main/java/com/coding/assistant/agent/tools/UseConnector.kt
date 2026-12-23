package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.text
import com.coding.assistant.agent.word
import com.coding.assistant.connectors.Connector
import com.coding.assistant.connectors.ConnectorManager
import com.coding.assistant.connectors.McpTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class UseConnector(private val connectors: ConnectorManager) : AgentTool {
    override val name = "use_connector"
    override val available: Boolean get() = connectors.active().isNotEmpty()
    override val description: String
        get() = "Use a connected service or account. First pass only connector to list its tools, then pass connector, tool and " +
            "arguments to call one. Connected: " +
            connectors.active().joinToString("; ") { "${it.id} (${it.summary.ifBlank { it.name }})" } + "."
    override val schema: ToolSchema
        get() = ToolSchema(
            name = name,
            description = description,
            parameters = mapOf(
                "connector" to ToolProperty("string", "Connector id"),
                "tool" to ToolProperty("string", "Tool name"),
                "arguments" to ToolProperty("object", "Tool arguments"),
            ),
            required = listOf("connector"),
        )
    override val timeoutSeconds = 120L

    private fun connector(args: ToolArgs): Connector? {
        val id = args.word("connector") ?: return connectors.active().singleOrNull()
        return connectors.active().firstOrNull { it.id.equals(id, true) || it.name.equals(id, true) }
    }

    override suspend fun review(args: ToolArgs): ApprovalRequest? {
        val connector = connector(args) ?: return null
        val name = args.word("tool") ?: return null
        val tool = connectors.toolsOf(connector.id).getOrThrow().firstOrNull { it.name == name } ?: return null
        val arguments = args.text("arguments") ?: if (required(tool).isEmpty()) "" else return null
        val canChangeThings = !tool.readOnly && (connector.custom || connectors.hasToken(connector.id) || connectors.signedIn(connector.id))
        return if (!canChangeThings) null
        else ApprovalRequest(ApprovalRequest.Kind.CONNECTOR, "${connector.name}: ${tool.name}\n$arguments".trimEnd())
    }

    override suspend fun execute(args: ToolArgs): ToolResult {
        val connector = connector(args) ?: return ToolResult.Error(
            "Unknown connector. Connected: ${connectors.active().joinToString { it.id }}",
        )
        val tools = connectors.toolsOf(connector.id).getOrElse {
            return ToolResult.Error("${connector.name} is unavailable: ${it.message}")
        }
        val name = args.word("tool") ?: return ToolResult.Success(list(connector, tools))
        val tool = tools.firstOrNull { it.name == name }
            ?: return ToolResult.Error("${connector.name} has no tool \"$name\".\n${list(connector, tools)}")
        val raw = args.text("arguments")
        if (raw == null && required(tool).isNotEmpty()) return ToolResult.Success(describe(tool))
        val arguments = runCatching { Json.parseToJsonElement(raw?.ifBlank { null } ?: "{}") as JsonObject }
            .getOrElse { return ToolResult.Error("arguments must be a JSON object.\n${describe(tool)}") }
        val missing = required(tool) - arguments.keys
        if (missing.isNotEmpty()) {
            return ToolResult.Error("Missing arguments: ${missing.joinToString()}\n${describe(tool)}")
        }
        return connectors.call(connector.id, tool.name, arguments).fold(
            onSuccess = { ToolResult.Success(it) },
            onFailure = { ToolResult.Error("${tool.name} failed: ${it.message}") },
        )
    }

    private fun required(tool: McpTool): Set<String> =
        (tool.inputSchema["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()

    private fun list(connector: Connector, tools: List<McpTool>): String = buildString {
        appendLine("Tools of ${connector.id}, with their arguments (* is required):")
        if (tools.size > MAX_DESCRIBED) append(tools.joinToString(", ") { it.name })
        else tools.forEach { appendLine("- ${it.name}(${inputs(it)}): ${it.description.trim().lineSequence().firstOrNull().orEmpty().take(120)}") }
    }.trimEnd()

    private fun inputs(tool: McpTool): String {
        val needed = required(tool)
        return (tool.inputSchema["properties"] as? JsonObject).orEmpty().keys.sortedByDescending { it in needed }.take(MAX_INPUTS)
            .joinToString { if (it in needed) "$it*" else it }
    }

    private fun describe(tool: McpTool): String = buildString {
        appendLine("${tool.name}: ${tool.description.take(600)}")
        appendLine("Arguments:")
        val needed = required(tool)
        (tool.inputSchema["properties"] as? JsonObject).orEmpty().forEach { (key, value) ->
            val spec = value as? JsonObject
            val type = (spec?.get("type") as? JsonPrimitive)?.content ?: "any"
            val about = (spec?.get("description") as? JsonPrimitive)?.content.orEmpty().take(160)
            val options = (spec?.get("enum") as? JsonArray)?.joinToString("|", " one of ").orEmpty()
            appendLine("- $key ($type${if (key in needed) ", required" else ""})$options $about".trimEnd())
        }
    }.trimEnd()

    private companion object {
        const val MAX_DESCRIBED = 40
        const val MAX_INPUTS = 8
    }
}
