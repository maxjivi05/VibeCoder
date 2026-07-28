package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RunShellCommand : AgentTool {
    var shell: SimpleShell? = null

    override val name: String = "run_shell_command"
    override val description: String =
        "Execute a shell command using the app's built-in shell (no /system/bin/sh dependency). " +
        "Supports pipes, redirects, and built-in commands (cd, pwd, ls, mkdir, rm, cp, mv, cat, " +
        "echo, grep, find, head, sort, wc, touch, chmod, which, env). " +
        "A full package manager ('pkg', also 'apt'/'apt-get') installs REAL compiled tools from " +
        "the Termux repo: python (+pip), nodejs (+npm), ruby, golang, rust, git, curl, wget, and " +
        "hundreds more; plus a bundled BusyBox for ~300 core applets. Just `pkg install <tool>` " +
        "then use it. " +
        "TO COMPILE AND RUN C: use TCC — `pkg install tcc`, then `tcc -run file.c` compiles AND " +
        "runs the program in one step (in-memory). The app auto-adds the include/runtime paths, so " +
        "you don't pass any -I/-L flags. (Note: clang/gcc are NOT usable here — Android blocks their " +
        "compile/link subprocesses; use tcc for C.) " +
        "Interpreted languages run directly: `python3 file.py`, `node file.js`. " +
        "External programs also resolve from /system/bin, /system/xbin, /vendor/bin. " +
        "Use this to install tools, compile/run C with tcc, run python/node scripts, git, etc."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "command" to ToolProperty(type = "string", description = "Shell command to execute"),
            "timeoutSeconds" to ToolProperty(type = "integer", description = "Timeout in seconds (optional, defaults to 30)"),
            "useRoot" to ToolProperty(type = "boolean", description = "Run as root via su if available (optional, defaults to false)"),
        ),
        required = listOf("command"),
    )

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val command = args["command"]?.toString()?.trim()
                ?: return@withContext ToolResult.Error("Missing required arg: command")
            val timeoutSeconds = (args["timeoutSeconds"] as? Number)?.toLong() ?: 30L
            val useRoot = args["useRoot"] as? Boolean ?: false

            val sh = shell
            if (sh == null) {
                return@withContext ToolResult.Error(
                    "Shell not initialized. The app context is not available yet."
                )
            }

            val workingDir = sh.getWorkingDir()

            // Root requested but the device isn't rooted (no `su`): don't fail with a cryptic
            // "Cannot run program su" — just run the command normally. At targetSdk 28 the app
            // can exec binaries + children without root anyway, so root is rarely needed.
            val rootProc = if (useRoot) runCatching {
                ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            }.getOrNull() else null

            if (useRoot && rootProc != null) {
                val proc = rootProc
                val finished = proc.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    return@withContext ToolResult.Error("Command timed out after ${timeoutSeconds}s:\n$command")
                }
                val output = proc.inputStream.bufferedReader().readText()
                val exitCode = proc.exitValue()
                val result = buildString {
                    appendLine("Exit code: $exitCode")
                    appendLine("Working dir: $workingDir")
                    if (output.isNotBlank()) {
                        appendLine("Output:")
                        appendLine(output.take(10000))
                        if (output.length > 10000) appendLine("... (truncated)")
                    }
                }
                return@withContext if (exitCode == 0) ToolResult.Success(result) else ToolResult.Error(result)
            }

            val result = sh.execute(command, timeoutSeconds)

            val response = buildString {
                appendLine("Exit code: ${result.exitCode}")
                appendLine("Working dir: $workingDir")
                if (result.output.isNotBlank()) {
                    appendLine("Output:")
                    appendLine(result.output.take(10000))
                    if (result.output.length > 10000) appendLine("... (truncated)")
                }
            }

            if (result.exitCode == 0) {
                ToolResult.Success(response)
            } else {
                ToolResult.Error(response)
            }
        } catch (e: Exception) {
            ToolResult.Error("Shell command failed: ${e.message}")
        }
    }
}
