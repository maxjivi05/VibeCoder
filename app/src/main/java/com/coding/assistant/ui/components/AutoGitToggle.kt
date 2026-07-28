package com.coding.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Commit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.coding.assistant.ui.theme.*

@Composable
fun AutoGitToggle(
    autoCommitEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    lastCommitMessage: String?,
    modifier: Modifier = Modifier,
) {
    val trackColor by animateColorAsState(
        targetValue = if (autoCommitEnabled) MatrixGreen.copy(alpha = 0.4f)
                      else NeuralSurfaceVariant,
        label = "trackColor",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (autoCommitEnabled) MatrixGreen else TextTertiary,
        label = "thumbColor",
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Commit,
            contentDescription = "Auto-git",
            tint = if (autoCommitEnabled) MatrixGreen else TextTertiary,
            modifier = Modifier.size(20.dp),
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Auto-Git Commit",
                style = MaterialTheme.typography.titleSmall,
                color = if (autoCommitEnabled) TextPrimary else TextSecondary,
            )
            if (autoCommitEnabled && lastCommitMessage != null) {
                Text(
                    text = "Last: $lastCommitMessage",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = "Auto `git add` + `git commit` after edits",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
            }
        }

        Switch(
            checked = autoCommitEnabled,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedTrackColor = trackColor,
                checkedThumbColor = thumbColor,
                uncheckedTrackColor = NeuralSurfaceVariant,
                uncheckedThumbColor = TextTertiary,
            ),
        )
    }
}
