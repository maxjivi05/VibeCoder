package com.coding.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.TaskMemory
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun TaskPanel(memory: TaskMemory, compact: Boolean, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    AnimatedVisibility(visible = memory.steps.isNotEmpty(), modifier = modifier) {
        AppCard(onClick = { expanded = !expanded }) {
            val done = memory.steps.count { it.status == TaskStep.DONE }
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.plan, done, memory.steps.size),
                        style = MaterialTheme.typography.titleSmall, color = TextPrimary,
                    )
                    Text(
                        memory.steps.firstOrNull { it.status == TaskStep.ACTIVE }?.text ?: memory.goal,
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                val progress by animateFloatAsState(done.toFloat() / memory.steps.size.coerceAtLeast(1), Motion.settle(), label = "plan")
                LinearProgressIndicator(
                    { progress }, Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp), color = Good, trackColor = Line,
                    gapSize = 0.dp, drawStopIndicator = {},
                )
                AnimatedVisibility(visible = expanded && !compact) {
                    Column(
                        Modifier.padding(top = 12.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        memory.steps.forEach { StepRow(it) }
                        if (memory.notes.isNotEmpty()) {
                            Text(stringResource(R.string.plan_notes), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                            memory.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextSecondary) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepRow(step: TaskStep) {
    val (icon, tint) = when (step.status) {
        TaskStep.DONE -> Icons.Default.CheckCircle to Good
        TaskStep.ACTIVE -> Icons.Default.PlayCircle to Accent
        else -> Icons.Default.RadioButtonUnchecked to TextTertiary
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(step.text, style = MaterialTheme.typography.bodySmall, color = if (step.status == TaskStep.DONE) TextTertiary else TextPrimary)
    }
}
