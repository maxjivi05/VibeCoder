package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.word
import com.coding.assistant.logs.LogArchive
import com.coding.assistant.logs.LogReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.coding.assistant.skills.SkillSet
import java.io.File

class ReviewLog(
    private val workspace: ToolWorkspace,
    private val reader: LogReader,
    private val suggest: suspend (fits: (SkillSet) -> Boolean) -> Boolean,
    private val load: (List<String>) -> String?,
    private val look: suspend (review: String) -> String?,
) : AgentTool {
    override val name = "review_log"
    override val description =
        "Scan a whole log file, log folder or zip of logs, however long, for known problems, the last step reached and the errors. Use it before reading a log."
    override val schema = ToolSchema(name, description, mapOf("filePath" to ToolProperty("string", "The log, folder or zip")), required = listOf("filePath"))

    override suspend fun execute(args: ToolArgs): ToolResult = withContext(Dispatchers.IO) {
        val path = args.word("filePath") ?: return@withContext ToolResult.Error("Missing required arg: filePath")
        val file = workspace.files.fileFor(path)?.takeIf(File::exists) ?: return@withContext ToolResult.Error("File not found: $path")
        val source = if (LogArchive.isZip(file)) LogArchive.unpack(file, File(file.parentFile, "${file.nameWithoutExtension}-logs")) else file
        if (LogArchive.logs(source).isEmpty()) return@withContext ToolResult.Error("$path has no log files")
        suggest { reader.belongsTo(it, file.name, source) }
        val review = reader.review(source.path, source, workspace.resultLimit)
        val skill = load(review.pack?.skills ?: listOf(LogReader.GENERAL))
        ToolResult.Success(listOfNotNull(review.text, skill, look(review.text)).joinToString("\n\n"))
    }
}
