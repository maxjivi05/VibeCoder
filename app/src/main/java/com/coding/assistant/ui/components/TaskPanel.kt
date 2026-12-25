package com.coding.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import com.coding.assistant.agent.TaskKind
import com.coding.assistant.agent.TaskMemory
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.LineStrong
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun TaskPanel(memory: TaskMemory, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = memory.steps.isNotEmpty(), modifier = modifier) {
        AppCard(onClick = onOpen) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.tasks_done, memory.doneSteps, memory.steps.size),
                        style = MaterialTheme.typography.titleSmall, color = TextPrimary,
                    )
                    val current = memory.steps.firstOrNull { it.status == TaskStep.ACTIVE } ?: memory.steps.firstOrNull { it.open }
                    Text(
                        current?.let { titleOf(it) } ?: memory.goal, style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                TaskProgress(memory)
            }
        }
    }
}

@Composable
private fun TaskProgress(memory: TaskMemory) {
    val progress by animateFloatAsState(memory.doneSteps.toFloat() / memory.steps.size.coerceAtLeast(1), Motion.settle(), label = "tasks")
    LinearProgressIndicator(
        { progress }, Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp), color = Good, trackColor = Line,
        gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
private fun titleOf(step: TaskStep): String = when (step.kind) {
    TaskKind.RESEARCH -> stringResource(R.string.task_research)
    TaskKind.CHECK -> stringResource(R.string.task_check)
    TaskKind.MEDIA -> step.media?.let { stringResource(R.string.task_create, stringResource(nameOf(it.kind)), it.path.substringAfterLast('/')) } ?: step.text
    else -> step.text
}

fun nameOf(kind: MediaKind): Int = when (kind) {
    MediaKind.IMAGE -> R.string.media_image
    MediaKind.VIDEO -> R.string.media_video
    MediaKind.SPEECH -> R.string.media_speech
    MediaKind.MUSIC -> R.string.media_music
    MediaKind.EFFECT -> R.string.media_effect
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskSheet(
    memory: TaskMemory,
    busy: Boolean,
    checks: Boolean,
    onAdd: (String) -> Unit,
    onAddCheck: () -> Unit,
    onRemove: (TaskStep) -> Unit,
    needsModel: (MediaRequest) -> Boolean,
    onGetModel: (MediaKind) -> Unit,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val add = {
        if (draft.isNotBlank()) onAdd(draft)
        draft = ""
    }
    AppSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp).animateContentSize(Motion.standard()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                Text(stringResource(R.string.tasks), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                if (memory.goal.isNotBlank()) {
                    Text(memory.goal, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (memory.steps.isNotEmpty()) TaskProgress(memory)
            }
            Column(Modifier.weight(1f, fill = false).heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                (if (checks && memory.steps.none { it.kind == TaskKind.CHECK }) memory.steps + plannedCheck else memory.steps).forEach { step ->
                    val missing = step.media?.takeIf { step.open && needsModel(it) }?.kind
                    StepRow(step, missing?.let { { onGetModel(it) } }, if (step.open && !(busy && step.status == TaskStep.ACTIVE)) ({ onRemove(step) }) else null)
                }
                if (memory.notes.isNotEmpty()) {
                    SectionLabel(stringResource(R.string.plan_notes), Modifier.padding(vertical = 8.dp))
                    memory.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextSecondary) }
                }
            }
            OutlinedTextField(
                draft, { draft = it }, Modifier.fillMaxWidth(), singleLine = true, shape = ControlShape,
                placeholder = { Text(stringResource(R.string.task_add), color = TextTertiary) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
                trailingIcon = {
                    IconButton(onClick = add, enabled = draft.isNotBlank()) { Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add)) }
                },
            )
            val ideas = listOf(R.string.task_idea_tests, R.string.task_idea_docs, R.string.task_idea_commit).map { stringResource(it) }
                .filter { idea -> memory.steps.none { it.text.equals(idea, true) } }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!checks) item { Idea(stringResource(R.string.task_check), onAddCheck) }
                items(ideas) { Idea(it) { onAdd(it) } }
            }
            if (!busy && memory.steps.any { step -> step.open && (step.byAgent || step.media?.let { !needsModel(it) } == true) }) {
                AppButton(stringResource(R.string.tasks_start), { onStart(); onDismiss() }, Modifier.fillMaxWidth(), icon = Icons.Default.PlayArrow)
            }
        }
    }
}

private val plannedCheck = TaskStep("", kind = TaskKind.CHECK)

@Composable
private fun Idea(text: String, onClick: () -> Unit) = AssistChip(
    onClick = onClick,
    label = { Text(text, style = MaterialTheme.typography.labelMedium) },
    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, tint = TextTertiary, modifier = Modifier.size(16.dp)) },
    shape = ControlShape, colors = AssistChipDefaults.assistChipColors(labelColor = TextSecondary), border = BorderStroke(1.dp, LineStrong),
)

@Composable
fun TaskChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(
        onClick = onClick, modifier = modifier,
        label = { Text(stringResource(R.string.tasks), style = MaterialTheme.typography.labelMedium) },
        leadingIcon = { Icon(Icons.Default.Checklist, contentDescription = null, tint = TextTertiary, modifier = Modifier.size(18.dp)) },
        shape = ControlShape, colors = AssistChipDefaults.assistChipColors(labelColor = TextSecondary), border = BorderStroke(1.dp, LineStrong),
    )
}

@Composable
private fun StepRow(step: TaskStep, onGetModel: (() -> Unit)?, onRemove: (() -> Unit)?) {
    val (icon, tint) = when (step.status) {
        TaskStep.DONE -> Icons.Default.CheckCircle to Good
        TaskStep.ACTIVE -> Icons.Default.PlayCircle to Accent
        else -> Icons.Default.RadioButtonUnchecked to TextTertiary
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(titleOf(step), style = MaterialTheme.typography.bodyMedium, color = if (step.open) TextPrimary else TextTertiary)
            step.media?.takeIf { step.open }?.let {
                Text(it.prompt, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onGetModel != null) TextButton(onClick = onGetModel) { Text(stringResource(R.string.media_get_model)) }
        if (onRemove != null) {
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.delete), tint = TextTertiary, modifier = Modifier.size(18.dp))
            }
        }
    }
}
