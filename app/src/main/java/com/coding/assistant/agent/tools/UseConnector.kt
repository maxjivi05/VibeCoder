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
import com.coding.assistant.connectors.McpClient
import com.coding.assistant.connectors.McpTool
import com.coding.assistant.connectors.ToolInputs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class UseConnector(private val connectors: ConnectorManager, private val room: () -> Int) : AgentTool {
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

    private class Request(val connector: Connector, val tool: McpTool, val arguments: JsonObject)

    private suspend fun read(args: ToolArgs): Result<Request> {
        fun stop(message: String) = Result.failure<Request>(IllegalArgumentException(message))
        val connector = connector(args) ?: return stop("Unknown connector. Connected: ${connectors.active().joinToString { it.id }}")
        val tools = connectors.toolsOf(connector.id).getOrElse { return stop("${connector.name} is unavailable: ${it.message}") }
        val name = args.word("tool")
        if (name == null || name in listing && tools.none { it.name == name }) return Result.failure(Answer(list(connector, tools)))
        val tool = tools.firstOrNull { it.name == name } ?: tools.singleOrNull { it.name.equals(name.replace('-', '_'), true) }
            ?: return stop("${connector.name} has no tool \"$name\".\n${list(connector, tools)}")
        val inputs = ToolInputs(tool.inputSchema)
        val raw = args.text("arguments")
        val beside = args - own
        val given = if (raw.isNullOrBlank()) {
            if (beside.isEmpty() && inputs.names.isNotEmpty()) {
                val alone = if (inputs.required.isEmpty()) "\nPass arguments {} to call it without any." else ""
                return Result.failure(Answer(describe(tool) + alone))
            }
            JsonObject(beside.mapValues { (_, value) -> plain(value) })
        } else {
            runCatching { Json.parseToJsonElement(raw) as JsonObject }.getOrElse { return stop("arguments must be a JSON object.\n${describe(tool)}") }
        }
        val arguments = inputs.fit(given)
        val missing = inputs.required - arguments.keys
        return if (missing.isEmpty()) Result.success(Request(connector, tool, arguments))
        else stop("Missing arguments: ${missing.joinToString()}\n${describe(tool)}")
    }

    private class Answer(val text: String) : Exception(text)

    private fun plain(value: Any): JsonPrimitive = when (value) {
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    override suspend fun review(args: ToolArgs): ApprovalRequest? {
        val request = read(args).getOrNull() ?: return null
        val connector = request.connector
        val canChangeThings = !request.tool.readOnly && connectors.isPrivate(connector.id)
        return if (!canChangeThings) null
        else ApprovalRequest(ApprovalRequest.Kind.CONNECTOR, "${connector.name}: ${request.tool.name}\n${readable(request.arguments)}".trimEnd())
    }

    private fun readable(arguments: JsonObject): String =
        arguments.entries.joinToString("\n") { (key, value) -> "$key: ${(value as? JsonPrimitive)?.content ?: value}" }

    override suspend fun execute(args: ToolArgs): ToolResult {
        val request = read(args).getOrElse {
            return if (it is Answer) ToolResult.Success(it.text) else ToolResult.Error(it.message.orEmpty())
        }
        return connectors.call(request.connector.id, request.tool.name, request.arguments).fold(
            onSuccess = { ToolResult.Success(it) },
            onFailure = {
                val help = if (it is McpClient.Failed) "\n${describe(request.tool)}" else ""
                ToolResult.Error("${request.tool.name} failed: ${it.message}$help")
            },
        )
    }

    private fun list(connector: Connector, tools: List<McpTool>): String {
        val head = "Tools of ${connector.id}, with their arguments (* is required):\n"
        val full = levels.map { (about, inputs) -> tools.joinToString("\n") { row(it, about, inputs) } }
        return head + (full.firstOrNull { head.length + it.length <= room() } ?: tools.joinToString(", ") { it.name })
    }

    private fun row(tool: McpTool, about: Int, count: Int): String {
        val inputs = ToolInputs(tool.inputSchema)
        val shown = inputs.names.take(count).joinToString { if (it in inputs.required) "$it*" else it }
        return "- ${tool.name}($shown): ${tool.description.trim().lineSequence().firstOrNull().orEmpty().take(about)}".trimEnd(':', ' ')
    }

    private fun describe(tool: McpTool): String =
        "${tool.name}: ${tool.description.trim().take(600)}\nArguments:\n${ToolInputs(tool.inputSchema).describe().ifEmpty { "none" }}"

    private companion object {
        val listing = setOf("list", "tools", "list_tools", "tools/list", "help")
        val own = setOf("connector", "tool", "arguments")
        val levels = listOf(120 to 8, 60 to 8, 60 to 3, 0 to 3)
    }
}
