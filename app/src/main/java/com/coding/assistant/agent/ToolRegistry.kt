package com.coding.assistant.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class ToolRegistry(tools: List<AgentTool>) {
    private val tools: Map<String, AgentTool> = tools.associateBy { it.name }

    data class Call(val tool: AgentTool, val args: ToolArgs)

    fun resolve(rawName: String, rawArgs: ToolArgs): Call? {
        val (name, args) = normalize(rawName.trim(), rawArgs)
        val tool = tools[name] ?: tools[aliases[name]] ?: return null
        return Call(tool, args)
    }

    private fun normalize(name: String, args: ToolArgs): Pair<String, ToolArgs> {
        if (name != SHELL) return name to args
        val command = args.word("command")
        if (command != null && command != SHELL && command in tools) {
            val inner = args["args"]?.toString()?.let(::parseArgs)
                ?: args.filterKeys { it != "command" && it != "args" && it != "timeoutSeconds" }
            return command to inner
        }
        if (command == null && "filePath" in args) {
            val target = when {
                "content" in args -> "write_file"
                "findText" in args || "findRegex" in args -> "edit_workspace_file"
                else -> "read_file"
            }
            return target to args
        }
        return name to args
    }

    suspend fun execute(call: Call): ToolResult {
        val seconds = call.tool.timeoutFor(call.args)
        return try {
            withTimeoutOrNull(seconds * 1000) { call.tool.execute(call.args) }
                ?: ToolResult.Error("${call.tool.name} timed out after ${seconds}s")
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            ToolResult.Error("${call.tool.name} was interrupted")
        } catch (e: Exception) {
            ToolResult.Error("${call.tool.name} failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun names(): List<String> = tools.values.filter { it.available }.map { it.name }

    fun schemas(): String = JsonArray(
        tools.values.filter { it.available }.map { tool ->
            buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", tool.name)
                    put("description", tool.description)
                    putJsonObject("parameters") {
                        put("type", "object")
                        putJsonObject("properties") {
                            tool.schema.parameters.forEach { (key, spec) ->
                                putJsonObject(key) {
                                    put("type", spec.type)
                                    if (spec.description.isNotEmpty()) put("description", spec.description)
                                }
                            }
                        }
                        putJsonArray("required") { tool.schema.required.forEach { add(it) } }
                    }
                }
            }
        },
    ).toString()

    fun describe(): String = tools.values.filter { it.available }.joinToString("\n") { tool ->
        val params = tool.schema.parameters.entries.joinToString("; ") { (key, spec) ->
            val optional = if (key in tool.schema.required) "" else ", optional"
            "$key (${spec.type}$optional) ${spec.description}".trimEnd()
        }
        "- ${tool.name}: ${tool.description} Args: $params"
    }

    companion object {
        private const val SHELL = "run_shell_command"
        private val aliases = mapOf(
            "edit_file" to "edit_workspace_file",
            "web_search" to "execute_web_research",
            "search_web" to "execute_web_research",
            "shell" to SHELL,
            "bash" to SHELL,
            "run_command" to SHELL,
            "grep" to "search_workspace",
            "search_files" to "search_workspace",
        )

        fun parseArgs(json: String): ToolArgs? {
            val element = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            return element.filterValues { it !is JsonNull }.mapValues { (_, value) ->
                if (value !is JsonPrimitive || value.isString) {
                    (value as? JsonPrimitive)?.content ?: value.toString()
                } else {
                    value.content.toBooleanStrictOrNull() ?: value.content.toLongOrNull() ?: value.content.toDoubleOrNull() ?: value.content
                }
            }
        }
    }
}
