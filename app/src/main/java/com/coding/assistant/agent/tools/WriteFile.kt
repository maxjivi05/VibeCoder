package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.SafeFileHelper
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class WriteFile : AgentTool {
    var safeFileHelper: SafeFileHelper = SafeFileHelper(null, null, null)

    override val name: String = "write_file"
    override val description: String =
        "Write content to a file, creating parent directories as needed. The path may be " +
        "relative to the active project root (e.g. \"src/main.py\") — the file is created " +
        "inside the project — or absolute. Use this to create or overwrite files."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty(type = "string", description = "File path — relative to the active project root (e.g. \"src/main.py\") or absolute"),
            "content" to ToolProperty(type = "string", description = "Full content to write to the file"),
        ),
        required = listOf("filePath", "content"),
    )

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val filePath = args["filePath"]?.toString()
                ?: return@withContext ToolResult.Error("Missing required arg: filePath")
            val content = args["content"]?.toString()
                ?: return@withContext ToolResult.Error("Missing required arg: content")

            // Reject obvious placeholder content — small models sometimes write "..." or a
            // lone "content here" comment intending to fill it in later, then loop. Push back
            // so the model writes the real file in one go instead of a stub.
            val stripped = content.trim()
            val looksLikePlaceholder = stripped == "..." || stripped.length < 3 ||
                Regex("""^<!--\s*(content|to be|placeholder|\.\.\.|todo|fill|generated).*-->$""",
                    RegexOption.IGNORE_CASE).containsMatchIn(stripped) ||
                Regex("""^(/\*\s*\.\.\.\s*\*/|//\s*\.\.\.|content( goes)? here|placeholder|todo)\.?$""",
                    RegexOption.IGNORE_CASE).matches(stripped)
            if (looksLikePlaceholder) {
                return@withContext ToolResult.Error(
                    "Refused to write placeholder content to $filePath (\"${stripped.take(40)}\"). " +
                    "Write the COMPLETE, real file content in one write_file call — no stubs or " +
                    "\"fill in later\" placeholders."
                )
            }

            safeFileHelper.writeText(filePath, content).fold(
                onSuccess = {
                    ToolResult.Success(
                        "File written: $filePath\n" +
                        "Size: ${content.length} bytes"
                    )
                },
                onFailure = { e ->
                    ToolResult.Error("Write failed: ${e.message}")
                }
            )
        } catch (e: Exception) {
            ToolResult.Error("Write failed: ${e.message}")
        }
    }
}
