package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun ShellLogView(
    entries: List<SimpleShell.ShellLogEntry>,
    runningCommand: String?,
    liveOutput: String,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty() && runningCommand == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.shell_empty), style = MaterialTheme.typography.bodyMedium, color = TextTertiary)
        }
        return
    }
    val state = rememberLazyListState()
    LaunchedEffect(entries.size, runningCommand) { state.animateScrollToItem(0) }
    LazyColumn(
        state = state,
        reverseLayout = true,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top),
    ) {
        if (runningCommand != null) {
            item(key = "running") { ShellEntry(runningCommand, liveOutput, null, Modifier.animateItem()) }
        }
        items(entries.asReversed(), key = { it.seq }) { entry ->
            ShellEntry(entry.command, entry.output, entry.exitCode, Modifier.animateItem())
        }
        item(key = "clear") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClear, enabled = entries.isNotEmpty()) { Text(stringResource(R.string.clear)) }
            }
        }
    }
}

@Composable
private fun ShellEntry(command: String, output: String, exitCode: Int?, modifier: Modifier) {
    Surface(color = NeuralSurface, shape = RoundedCornerShape(8.dp), modifier = modifier.fillMaxWidth()) {
        SelectionContainer {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (exitCode == null) PulsingDot(MatrixGreen)
                    Text(
                        "$ $command", style = MaterialTheme.typography.bodySmall, color = TextPrimary,
                        fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f),
                    )
                    if (exitCode != null && exitCode != 0) {
                        Text(stringResource(R.string.exit_code, exitCode), style = MaterialTheme.typography.labelSmall, color = PulsingRed)
                    }
                }
                if (output.isNotBlank()) {
                    Text(
                        output.trimEnd(), style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
