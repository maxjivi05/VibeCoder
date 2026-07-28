package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.SafeFileHelper
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class EditWorkspaceFile : AgentTool {
    var safeFileHelper: SafeFileHelper = SafeFileHelper(null, null, null)

    override val name: String = "edit_workspace_file"
    override val description: String =
        "Edit a file in the workspace using regex find-and-replace. Returns diff summary."
    override val schema: ToolSchema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "filePath" to ToolProperty(type = "string", description = "File path — relative to the active project root (e.g. \"src/main.py\") or absolute"),
            "findRegex" to ToolProperty(type = "string", description = "Multiline regex pattern to match"),
            "replaceString" to ToolProperty(type = "string", description = "Replacement text"),
        ),
        required = listOf("filePath", "findRegex", "replaceString"),
    )

    override suspend fun execute(args: Map<String, Any>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val filePath = args["filePath"]?.toString()
                ?: return@withContext ToolResult.Error("Missing required arg: filePath")
            val findRegex = args["findRegex"]?.toString() ?: ""
            val replaceString = args["replaceString"]?.toString() ?: ""

            // File creation: if file doesn't exist, write replaceString as content
            if (!safeFileHelper.exists(filePath)) {
                safeFileHelper.writeText(filePath, replaceString).fold(
                    onSuccess = {
                        return@withContext ToolResult.Success(
                            "File created: $filePath\n" +
                            "Size: ${replaceString.length} bytes\n" +
                            "SHA256: ${sha256(replaceString)}"
                        )
                    },
                    onFailure = { e ->
                        return@withContext ToolResult.Error("Create failed: ${e.message}")
                    }
                )
            }

            if (!safeFileHelper.isFile(filePath)) {
                return@withContext ToolResult.Error("Not a file: $filePath")
            }

            val originalResult = safeFileHelper.readText(filePath)
            if (originalResult.isFailure) {
                return@withContext ToolResult.Error("File not readable: ${originalResult.exceptionOrNull()?.message}")
            }
            val originalContent = originalResult.getOrThrow()

            // Empty findRegex means replace entire file content
            if (findRegex.isBlank()) {
                safeFileHelper.writeText(filePath, replaceString).fold(
                    onSuccess = {
                        return@withContext ToolResult.Success(
                            "File overwritten: $filePath\n" +
                            "Size: ${replaceString.length} bytes\n" +
                            "SHA256: ${sha256(replaceString)}"
                        )
                    },
                    onFailure = { e ->
                        return@withContext ToolResult.Error("Write failed: ${e.message}")
                    }
                )
            }

            val originalHash = sha256(originalContent)

            val regex = try {
                Regex(findRegex, setOf(RegexOption.MULTILINE))
            } catch (e: Exception) {
                return@withContext ToolResult.Error("Invalid regex '$findRegex': ${e.message}")
            }

            val matchCount = regex.findAll(originalContent).count()
            if (matchCount == 0) {
                return@withContext ToolResult.Error(
                    "Regex '$findRegex' did not match any content in $filePath"
                )
            }

            val newContent = originalContent.replace(regex, replaceString)
            if (newContent == originalContent) {
                return@withContext ToolResult.Error(
                    "Regex matched $matchCount times but replacement produced no changes"
                )
            }

            // Create backup (always try direct for backup, saved alongside original)
            try {
                val backupFile = File(File(filePath).parentFile, "${File(filePath).name}.bak")
                backupFile.writeText(originalContent)
            } catch (_: Exception) {}

            // Write new content
            safeFileHelper.writeText(filePath, newContent).fold(
                onSuccess = {
                    val newHash = sha256(newContent)
                    val linesChanged = countChangedLines(originalContent, newContent)
                    ToolResult.Success(
                        "File edited: $filePath\n" +
                        "Matches found: $matchCount, Lines changed: $linesChanged\n" +
                        "SHA256: $newHash"
                    )
                },
                onFailure = { e ->
                    ToolResult.Error("Write failed after regex: ${e.message}")
                }
            )
        } catch (e: Exception) {
            ToolResult.Error("Edit failed: ${e.message}")
        }
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun countChangedLines(original: String, modified: String): Int {
        val origLines = original.lines()
        val modLines = modified.lines()
        val maxLen = maxOf(origLines.size, modLines.size)
        return (0 until maxLen).count { i ->
            origLines.getOrElse(i) { "" } != modLines.getOrElse(i) { "" }
        }
    }
}
