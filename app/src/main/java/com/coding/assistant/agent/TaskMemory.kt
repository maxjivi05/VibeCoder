package com.coding.assistant.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TaskStep(val text: String, val status: String = PENDING) {
    companion object {
        const val PENDING = "pending"
        const val ACTIVE = "active"
        const val DONE = "done"
    }
}

@Serializable
data class TaskMemory(
    val goal: String = "",
    val steps: List<TaskStep> = emptyList(),
    val notes: List<String> = emptyList(),
    val files: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = goal.isBlank() && steps.isEmpty() && notes.isEmpty() && files.isEmpty()
    val doneSteps: Int get() = steps.count { it.status == TaskStep.DONE }

    fun withPlan(goal: String?, steps: List<TaskStep>?, note: String?): TaskMemory = copy(
        goal = goal?.trim()?.take(MAX_TEXT) ?: this.goal,
        steps = steps?.take(MAX_STEPS)?.map { it.copy(text = it.text.trim().take(MAX_TEXT)) } ?: this.steps,
        notes = if (note.isNullOrBlank()) notes else (notes - note.trim() + note.trim().take(MAX_TEXT)).takeLast(MAX_NOTES),
    )

    fun withFile(path: String, action: String): TaskMemory {
        val previous = files[path]
        val merged = if (previous == "created" && action == "edited") previous else action
        val next = LinkedHashMap(files).apply { remove(path); put(path, merged) }
        return copy(files = next.entries.toList().takeLast(MAX_FILES).associate { it.key to it.value })
    }

    fun render(): String {
        if (isEmpty) return ""
        return buildString {
            appendLine("[TASK STATE - kept for you automatically, trust it over your memory]")
            if (goal.isNotBlank()) appendLine("Goal: $goal")
            if (steps.isNotEmpty()) {
                appendLine("Plan:")
                steps.forEachIndexed { i, step ->
                    val mark = when (step.status) {
                        TaskStep.DONE -> "x"
                        TaskStep.ACTIVE -> ">"
                        else -> " "
                    }
                    appendLine("  [$mark] ${i + 1}. ${step.text}")
                }
            }
            if (notes.isNotEmpty()) {
                appendLine("Notes:")
                notes.forEach { appendLine("  - $it") }
            }
            if (files.isNotEmpty()) {
                appendLine("Files changed so far: " + files.entries.joinToString(", ") { "${it.key} (${it.value})" })
            }
        }.trimEnd()
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private const val MAX_TEXT = 240
        private const val MAX_STEPS = 12
        private const val MAX_NOTES = 10
        private const val MAX_FILES = 24
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String): TaskMemory =
            if (text.isBlank()) TaskMemory()
            else runCatching { json.decodeFromString(serializer(), text) }.getOrDefault(TaskMemory())
    }
}
