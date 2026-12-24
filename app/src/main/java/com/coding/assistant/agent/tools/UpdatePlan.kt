package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.text
import com.coding.assistant.agent.word
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class UpdatePlan(private val workspace: ToolWorkspace) : AgentTool {
    override val name = "update_plan"
    override val description =
        "Save the goal, steps and important facts so they are never forgotten. Use it for any task " +
            "with several steps, and again whenever a step is finished."
    override val schema = ToolSchema(
        name = name,
        description = description,
        parameters = mapOf(
            "goal" to ToolProperty("string", "What the user wants"),
            "steps" to ToolProperty("string", "All steps, one per line: [x] done, [>] in progress, [ ] to do"),
            "note" to ToolProperty("string", "One fact or decision to remember"),
        ),
        required = emptyList(),
    )

    override suspend fun execute(args: ToolArgs): ToolResult {
        val goal = args.word("goal")
        val steps = args.text("steps")?.let(::parseSteps)?.takeIf { it.isNotEmpty() }
        val note = args.word("note")
        if (goal == null && steps == null && note == null) {
            return ToolResult.Error("Nothing to save. Pass goal, steps or note.")
        }
        val before = workspace.memory.value
        val done = before.doneSteps
        val now = before.withPlan(goal, steps, note)
        val next = now.agentSteps.firstOrNull { it.status != TaskStep.DONE }?.let { "Now do this step with another tool: ${it.text}" }.orEmpty()
        if (now == before) return ToolResult.Error("The plan already says exactly this, so nothing changed. Do not send it again. $next".trim())
        workspace.memory.update { it.withPlan(goal, steps, note) }
        if (workspace.memory.value.doneSteps > done) workspace.advance()
        return ToolResult.Success("Plan saved. $next".trim())
    }

    companion object {
        private val marker = Regex("""^(?:[-*]|\d+[.)])?\s*\[(.?)]\s*(?:\d+[.)]\s*)?(.+)$""")
        private val bullet = Regex("""^(?:[-*]|\d+[.)])\s+""")

        fun parseSteps(text: String): List<TaskStep> {
            val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
            if (array != null) {
                return array.mapNotNull { item ->
                    when (item) {
                        is JsonPrimitive -> parseLine(item.content)
                        is JsonObject -> fromObject(item)
                        else -> null
                    }
                }
            }
            return text.lines().mapNotNull(::parseLine)
        }

        private fun fromObject(item: JsonObject): TaskStep? {
            fun field(vararg names: String) = names.firstNotNullOfOrNull { (item[it] as? JsonPrimitive)?.content }
            val label = field("text", "step", "title", "content")?.takeIf { it.isNotBlank() } ?: return null
            val status = when (field("status", "state")?.lowercase().orEmpty()) {
                "done", "completed", "complete" -> TaskStep.DONE
                "active", "in_progress", "in progress", "doing" -> TaskStep.ACTIVE
                else -> TaskStep.PENDING
            }
            return TaskStep(label, status)
        }

        private fun parseLine(line: String): TaskStep? {
            val clean = line.trim()
            if (clean.isEmpty()) return null
            val match = marker.find(clean) ?: return TaskStep(clean.replace(bullet, ""))
            val status = when (match.groupValues[1].lowercase()) {
                "x" -> TaskStep.DONE
                ">", "~", "-" -> TaskStep.ACTIVE
                else -> TaskStep.PENDING
            }
            return TaskStep(match.groupValues[2], status)
        }
    }
}
