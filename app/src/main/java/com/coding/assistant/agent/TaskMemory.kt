package com.coding.assistant.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class TaskKind { RESEARCH, WORK, USER, MEDIA, CHECK }

@Serializable
data class TaskStep(
    val text: String,
    val status: String = PENDING,
    val kind: TaskKind = TaskKind.WORK,
    val media: MediaRequest? = null,
) {
    val open: Boolean get() = status != DONE
    val key: String get() = "$kind:${text.lowercase()}"
    val byAgent: Boolean get() = kind == TaskKind.WORK || kind == TaskKind.USER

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
    val check: Boolean? = null,
) {
    val isEmpty: Boolean get() = goal.isBlank() && steps.isEmpty() && notes.isEmpty() && files.isEmpty()
    val doneSteps: Int get() = steps.count { !it.open }
    val agentSteps: List<TaskStep> get() = steps.filter { it.byAgent }
    val openMedia: List<TaskStep> get() = steps.filter { it.kind == TaskKind.MEDIA && it.open }

    private fun ordered(steps: List<TaskStep>): List<TaskStep> = steps.distinctBy { it.key }.sortedBy { it.kind }

    fun withPlan(goal: String?, steps: List<TaskStep>?, note: String?): TaskMemory = copy(
        goal = goal?.trim()?.take(MAX_TEXT) ?: this.goal,
        steps = steps?.let(::replan) ?: this.steps,
        notes = if (note.isNullOrBlank()) notes else (notes - note.trim() + note.trim().take(MAX_TEXT)).takeLast(MAX_NOTES),
    )

    private fun replan(plan: List<TaskStep>): List<TaskStep> {
        val sent = plan.map { it.copy(text = it.text.removeSuffix(FROM_USER).trim().take(MAX_TEXT)) }
        val kept = steps.filter { it.kind != TaskKind.WORK }.map { step ->
            val update = sent.firstOrNull { it.text.equals(step.text, true) }
            if (step.kind == TaskKind.USER && update != null) step.copy(status = update.status) else step
        }
        val work = sent.filter { step -> kept.none { it.text.equals(step.text, true) } }.take(MAX_STEPS)
        return ordered(work + kept)
    }

    fun beginTurn(): TaskMemory {
        val left = steps.filter { it.open && it.kind != TaskKind.RESEARCH && it.kind != TaskKind.CHECK }
        val finished = left.none { it.byAgent }
        return copy(
            goal = if (finished) "" else goal,
            steps = if (finished) left else steps.filter { it.kind != TaskKind.RESEARCH && it.kind != TaskKind.CHECK },
        )
    }

    fun with(step: TaskStep): TaskMemory {
        val clean = step.copy(text = step.text.trim().take(MAX_TEXT))
        if (clean.text.isEmpty()) return this
        val known = steps.any { it.key == clean.key }
        return copy(steps = ordered(if (known) steps.map { if (it.key == clean.key) clean else it } else steps + clean))
    }

    fun without(step: TaskStep): TaskMemory = copy(
        steps = steps.filterNot { it.key == step.key }, check = if (step.kind == TaskKind.CHECK) false else check,
    )

    fun without(kind: TaskKind): TaskMemory = copy(steps = steps.filterNot { it.kind == kind })

    fun mark(kind: TaskKind, status: String): TaskMemory = copy(steps = steps.map { if (it.kind == kind) it.copy(status = status) else it })

    fun mark(step: TaskStep, status: String): TaskMemory = copy(steps = steps.map { if (it.key == step.key) it.copy(status = status) else it })

    fun checks(byDefault: Boolean): Boolean = check ?: byDefault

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
            if (agentSteps.isNotEmpty()) {
                appendLine("Plan:")
                agentSteps.forEachIndexed { i, step ->
                    val mark = when (step.status) {
                        TaskStep.DONE -> "x"
                        TaskStep.ACTIVE -> ">"
                        else -> " "
                    }
                    appendLine("  [$mark] ${i + 1}. ${step.text}${if (step.kind == TaskKind.USER) FROM_USER else ""}")
                }
            }
            if (openMedia.isNotEmpty()) {
                appendLine("The app creates these files after your work, so refer to them as if they exist: " + openMedia.joinToString { it.media?.path ?: it.text })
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
        private const val FROM_USER = " (added by the user)"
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
