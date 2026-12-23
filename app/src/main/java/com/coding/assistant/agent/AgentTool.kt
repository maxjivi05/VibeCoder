package com.coding.assistant.agent

import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

sealed class ToolResult {
    data class Success(val output: String) : ToolResult()
    data class Error(val message: String) : ToolResult()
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

data class ApprovalRequest(
    val kind: Kind,
    val detail: String,
    val diff: DiffHunk? = null,
    val mandatory: Boolean = kind != Kind.EDIT,
    val id: Long = ids.incrementAndGet(),
) {
    private companion object {
        val ids = AtomicLong()
    }

    enum class Kind { EDIT, COMMAND, GIT, GITHUB, CONNECTOR, ONLINE }
}

typealias ToolArgs = Map<String, Any>

interface AgentTool {
    val name: String
    val description: String
    val schema: ToolSchema
    val timeoutSeconds: Long get() = 60L
    val available: Boolean get() = true

    fun timeoutFor(args: ToolArgs): Long = timeoutSeconds

    suspend fun review(args: ToolArgs): ApprovalRequest? = null

    suspend fun execute(args: ToolArgs): ToolResult
}

fun ToolArgs.text(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { this[it]?.toString() }

fun ToolArgs.word(vararg keys: String): String? = text(*keys)?.trim()?.takeIf { it.isNotEmpty() }

fun ToolArgs.int(key: String): Int? = when (val v = this[key]) {
    is Number -> v.toInt()
    is String -> v.trim().toDoubleOrNull()?.toInt()
    else -> null
}

fun ToolArgs.flag(key: String): Boolean = when (val v = this[key]) {
    is Boolean -> v
    is String -> v.trim().equals("true", ignoreCase = true)
    else -> false
}
