package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ui.theme.*

/**
 * Terminal-style view of everything the session's shell has executed. Lets the user
 * tab between the chat and the live shell to watch what the agent is doing.
 */
@Composable
fun ShellLogView(
    entries: List<SimpleShell.ShellLogEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    // Follow the tail as new commands run.
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) listState.scrollToItem(entries.size - 1)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Shell activity",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${entries.size}",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
            )
            TextButton(onClick = onClear, enabled = entries.isNotEmpty()) {
                Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Clear", style = MaterialTheme.typography.labelSmall)
            }
        }
        HorizontalDivider(color = GridLine, thickness = 0.5.dp)

        if (entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No shell commands yet.\nCommands the agent runs will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { it.seq }) { e ->
                    ShellEntryRow(e)
                }
            }
        }
    }
}

@Composable
private fun ShellEntryRow(e: SimpleShell.ShellLogEntry) {
    Surface(
        color = NeuralSurface,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = "$ ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MatrixGreen,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = e.command,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (e.exitCode == 0) "✓" else "exit ${e.exitCode}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (e.exitCode == 0) TextTertiary else PulsingRed,
                )
            }
            if (e.output.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = e.output.trimEnd(),
                    style = MaterialTheme.typography.bodySmall,
                    color = TerminalAmber,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
