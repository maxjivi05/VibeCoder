package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.word
import com.coding.assistant.skills.Skill

class UseSkill(private val skills: () -> List<Skill>, private val load: (id: String) -> String?) : AgentTool {
    override val name = "use_skill"
    override val available: Boolean get() = skills().isNotEmpty()
    override val description: String get() = "Read a guide on how to do a kind of work well. Guides: ${skills().joinToString { it.id }}."
    override val schema: ToolSchema
        get() = ToolSchema(name, description, mapOf("name" to ToolProperty("string", "One of the guides")), required = listOf("name"))

    override suspend fun execute(args: ToolArgs): ToolResult {
        val id = args.word("name", "skill") ?: return ToolResult.Error("Missing required arg: name")
        return load(id)?.let { ToolResult.Success(it) } ?: ToolResult.Error("No guide \"$id\". Guides: ${skills().joinToString { it.id }}")
    }
}
