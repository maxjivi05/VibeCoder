package com.coding.assistant.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.Effort
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.LineStrong
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
private fun nameOf(effort: Effort): String = stringResource(
    when (effort) {
        Effort.LOW -> R.string.effort_low
        Effort.MEDIUM -> R.string.effort_medium
        Effort.HIGH -> R.string.effort_high
        Effort.VERY_HIGH -> R.string.effort_very_high
    },
)

@Composable
fun EffortControl(effort: Effort, onSelect: (Effort) -> Unit, modifier: Modifier = Modifier) =
    SegmentedControl(Effort.entries, effort, label = { nameOf(it) }, onSelect = onSelect, modifier = modifier)

@Composable
fun EffortChip(effort: Effort, onSelect: (Effort) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        AssistChip(
            onClick = { open = true },
            label = { Text(stringResource(R.string.effort_named, nameOf(effort)), style = MaterialTheme.typography.labelMedium) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = TextTertiary, modifier = Modifier.size(18.dp)) },
            shape = ControlShape,
            colors = AssistChipDefaults.assistChipColors(labelColor = TextSecondary),
            border = BorderStroke(1.dp, LineStrong),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = ControlShape, border = BorderStroke(1.dp, LineStrong)) {
            Effort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(nameOf(option)) },
                    trailingIcon = if (option == effort) ({ Icon(Icons.Default.Check, contentDescription = null, tint = Accent) }) else null,
                    onClick = { open = false; onSelect(option) },
                )
            }
        }
    }
}
