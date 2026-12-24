package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.RiskPolicy
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.flag
import com.coding.assistant.agent.int
import com.coding.assistant.agent.word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RunShellCommand(
    private val shell: SimpleShell,
    private val workspace: ToolWorkspace,
) : AgentTool {
    override val name = "run_shell_command"
    override val description =
        "Run a shell command in the project folder. 'pkg install <name>' adds tools such as python " +
            "or nodejs. Use the git tool for git. To build and run C use 'pkg install tcc' then 'tcc -run file.c' " +
            "(gcc and clang do not work here)."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "command" to ToolProperty("string", "The command"),
            "timeoutSeconds" to ToolProperty("integer", "Default 60, at most 900"),
            "useRoot" to ToolProperty("boolean", "Run as root on a rooted device"),
        ),
        required = listOf("command"),
    )

    override fun timeoutFor(args: ToolArgs): Long = seconds(args) + GRACE_SECONDS

    private fun seconds(args: ToolArgs): Long {
        val installs = args.word("command")?.contains(Regex("""\b(?:pkg|apt|apt-get|npm|pip3?|cargo)\s+(?:install|i|add|build)\b""")) == true
        return (args.int("timeoutSeconds")?.toLong() ?: if (installs) 600L else 60L).coerceIn(1L, 900L)
    }

    override suspend fun review(args: ToolArgs): ApprovalRequest? {
        val command = args.word("command") ?: return null
        val risky = workspace.sandboxed || args.flag("useRoot") || RiskPolicy.needsApproval(command) ||
            shell.writesOf(command).any { !workspace.isInsideProject(it.path) }
        return if (risky) ApprovalRequest(ApprovalRequest.Kind.COMMAND, command) else null
    }

    override suspend fun execute(args: ToolArgs): ToolResult {
        val command = args.word("command") ?: return ToolResult.Error("Missing required arg: command")
        withContext(Dispatchers.IO) { shell.writesOf(command).forEach(workspace::remember) }
        val result = shell.execute(command, seconds(args), args.flag("useRoot"))
        val output = listOfNotNull(
            result.output.trimEnd().ifEmpty { null },
            shell.movedTo?.let { "(now in ${it.path})" },
            ShellSyntax.missingToolHint(result.output),
            "Pass a larger timeoutSeconds if it needs longer.".takeIf { result.exitCode == SimpleShell.EXIT_TIMEOUT },
        ).joinToString("\n")
        return if (result.exitCode == 0) ToolResult.Success(output.ifEmpty { "(finished with no output)" })
        else ToolResult.Error("exit code ${result.exitCode}\n$output".trimEnd())
    }

    private companion object {
        const val GRACE_SECONDS = 15L
    }
}
