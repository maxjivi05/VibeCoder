package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.SafeFileHelper
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ReadFile : AgentTool {
    var safeFileHelper: SafeFileHelper = SafeFileHelper(null, null, null)

    private companion object {
        // Hard ceiling (~256 KB) regardless of requested maxBytes.
        const val MAX_READ_BYTES = 262_144
    }

    override val name: String = "read_file"
    override val description: String =
        "Read the contents of a file. The path may be relative to the active project root " +
        "(e.g. \"src/main.py\") or absolute. Returns the content or an error if not found."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty(type = "string", description = "File path — relative to the active project root (e.g. \"src/main.py\") or absolute"),
            "maxBytes" to ToolProperty(type = "integer", description = "Maximum bytes to read (optional, defaults to 50000)"),
        ),
        required = listOf("filePath"),
    )

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val filePath = args["filePath"]?.toString()
                ?: return@withContext ToolResult.Error("Missing required arg: filePath")
            // Cap the read so a huge/binary file can't OOM the app or blow the context.
            val maxBytes = ((args["maxBytes"] as? Number)?.toInt() ?: 24_000).coerceIn(1, MAX_READ_BYTES)

            if (!safeFileHelper.exists(filePath)) {
                return@withContext ToolResult.Error("File not found: $filePath")
            }
            if (!safeFileHelper.isFile(filePath)) {
                return@withContext ToolResult.Error("Not a file: $filePath")
            }

            safeFileHelper.readTextLimited(filePath, maxBytes).fold(
                onSuccess = { rr ->
                    val note = if (rr.truncated) {
                        "\n... (truncated — showing ${rr.text.length} of ${rr.totalBytes} bytes; " +
                            "pass a larger maxBytes or read a specific section)"
                    } else ""
                    ToolResult.Success(
                        "File: $filePath\n" +
                        "Size: ${rr.totalBytes / 1024} KB\n" +
                        "---\n${rr.text}$note"
                    )
                },
                onFailure = { e ->
                    ToolResult.Error("File not readable: $filePath (${e.message})")
                }
            )
        } catch (e: Exception) {
            ToolResult.Error("Read failed: ${e.message}")
        }
    }
}
