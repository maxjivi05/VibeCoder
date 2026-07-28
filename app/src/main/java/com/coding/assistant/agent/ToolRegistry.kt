package com.coding.assistant.agent

import android.content.Context
import android.net.Uri
import com.coding.assistant.agent.tools.BusyBoxManager
import com.coding.assistant.agent.tools.CloneGitHubRepo
import com.coding.assistant.agent.tools.EditWorkspaceFile
import com.coding.assistant.agent.tools.ReadFile
import com.coding.assistant.agent.tools.RunShellCommand
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.agent.tools.WebResearchTool
import com.coding.assistant.agent.tools.WriteFile
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject

sealed class ToolResult {
    data class Success(val output: String) : ToolResult()
    data class Error(val message: String) : ToolResult()
}

interface AgentTool {
    val name: String
    val description: String
    val schema: ToolSchema
    suspend fun execute(args: Map<String, Any>): ToolResult
}

@Serializable
data class ToolProperty(
    val type: String,
    val description: String = "",
)

@Serializable
data class ToolSchema(
    val name: String,
    val description: String,
    val parameters: Map<String, ToolProperty>,
    val required: List<String>,
)

class ToolRegistry(
    private val runShellCommand: RunShellCommand = RunShellCommand(),
    private val readFile: ReadFile = ReadFile(),
    private val writeFile: WriteFile = WriteFile(),
    private val cloneGitHubRepo: CloneGitHubRepo = CloneGitHubRepo(),
    private val editWorkspaceFile: EditWorkspaceFile = EditWorkspaceFile(),
    private val webResearchTool: WebResearchTool = WebResearchTool(),
) {
    private var safeFileHelper: SafeFileHelper = SafeFileHelper(null, null, null)

    fun setWorkspace(context: Context?, rootUri: Uri?, rootName: String?) {
        safeFileHelper = SafeFileHelper(context, rootUri, rootName)
        readFile.safeFileHelper = safeFileHelper
        writeFile.safeFileHelper = safeFileHelper
        editWorkspaceFile.safeFileHelper = safeFileHelper

        if (context != null) {
            // Prefer the app-wide shared shell so the agent, workspace and git ops all
            // use the same package prefix, PATH, env and working directory.
            val shared = (context.applicationContext as? com.coding.assistant.MainApplication)?.shell
            val sh = shared ?: SimpleShell(context).also { it.busyBox = BusyBoxManager(context) }
            runShellCommand.shell = sh
            cloneGitHubRepo.shell = sh
        }
    }

    fun setGitEnv(env: Map<String, String>) {
        runShellCommand.shell?.setEnvOverrides(env)
        // The same token raises the GitHub API rate limit for repo search in web research.
        webResearchTool.githubToken = env["GH_TOKEN"] ?: env["GITHUB_TOKEN"]
    }

    fun readText(filePath: String): Result<String> = safeFileHelper.readText(filePath)
    companion object {
        private const val DEFAULT_TIMEOUT_MS = 60_000L
        private const val MAX_TIMEOUT_MS = 900_000L
    }

    private val tools: Map<String, AgentTool> = mapOf(
        runShellCommand.name to runShellCommand,
        readFile.name to readFile,
        writeFile.name to writeFile,
        cloneGitHubRepo.name to cloneGitHubRepo,
        editWorkspaceFile.name to editWorkspaceFile,
        webResearchTool.name to webResearchTool,
    )

    fun getTool(name: String): AgentTool? = tools[name]

    /** Parse a JSON object string into a flat arg map (nested objects kept as JSON strings). */
    private fun jsonToMap(s: String): Map<String, Any> = try {
        kotlinx.serialization.json.Json.parseToJsonElement(s).jsonObject.mapValues { (_, v) ->
            (v as? kotlinx.serialization.json.JsonPrimitive)?.let {
                if (it.isString) it.content else (it.content.toDoubleOrNull() ?: it.content)
            } ?: v.toString()
        }
    } catch (_: Exception) { emptyMap() }

    /**
     * Small models often mis-route tool calls — e.g. calling run_shell_command with
     * write_file's args, or `command:"write_file"` with a nested `args` object. Detect those
     * and dispatch to the tool the model actually meant, so the call succeeds instead of
     * failing with a confusing "Missing arg: command" / "Cannot run program write_file".
     */
    private fun normalizeCall(name: String, args: Map<String, Any>): Pair<String, Map<String, Any>> {
        if (name != "run_shell_command") return name to args
        val cmd = (args["command"] as? String)?.trim()
        // A) run_shell_command wrapping another tool: {command:"write_file", args:{...}}
        if (!cmd.isNullOrBlank() && tools.containsKey(cmd) && cmd != "run_shell_command") {
            val inner = when (val raw = args["args"]) {
                is String -> jsonToMap(raw)
                is Map<*, *> -> raw.entries.associate { it.key.toString() to (it.value ?: "") }
                else -> args.filterKeys { it != "command" && it != "args" && it != "timeoutSeconds" }
            }
            return cmd to inner
        }
        // B) run_shell_command handed a file-tool's args directly (no shell `command`).
        if (cmd.isNullOrBlank() && args.containsKey("filePath")) {
            val target = when {
                args.containsKey("content") -> "write_file"
                args.containsKey("findRegex") -> "edit_workspace_file"
                else -> "read_file"
            }
            return target to args
        }
        return name to args
    }

    suspend fun execute(rawName: String, rawArgs: Map<String, Any>, timeoutMs: Long? = null): ToolResult {
        val (name, args) = normalizeCall(rawName, rawArgs)
        val tool = tools[name] ?: return ToolResult.Error("Unknown tool: $name")
        // Honor a caller-requested timeout (e.g. long `pkg install`/compile runs) with a
        // buffer over the command's own timeout, capped so a tool can't hang forever.
        val effective = timeoutMs ?: run {
            val secs = (args["timeoutSeconds"] as? Number)?.toLong()
            if (secs != null) (secs * 1000 + 15_000).coerceIn(DEFAULT_TIMEOUT_MS, MAX_TIMEOUT_MS)
            else DEFAULT_TIMEOUT_MS
        }
        return try {
            withTimeout(effective) {
                tool.execute(args)
            }
        } catch (e: TimeoutCancellationException) {
            ToolResult.Error("Tool '$name' timed out after ${effective}ms")
        } catch (e: Exception) {
            ToolResult.Error("Tool '$name' threw: ${e::class.simpleName}: ${e.message}")
        }
    }

    fun getToolDescriptions(): String {
        return tools.values.joinToString("\n") { tool ->
            val params = tool.schema.parameters.entries.joinToString(", ") { (k, v) ->
                "${k}: ${v.type}${if (k in tool.schema.required) " (required)" else ""}"
            }
            "  - ${tool.name}: ${tool.description} Args: {$params}"
        }
    }

    fun getToolSchemas(): List<ToolSchema> {
        return tools.values.map { it.schema }
    }
}
