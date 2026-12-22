package com.coding.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.DiffHunk
import com.coding.assistant.agent.DiffLine
import com.coding.assistant.agent.DiffLineType
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralBackground
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalSheet(request: ApprovalRequest?, onAnswer: (Boolean) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var shown by remember { mutableStateOf<ApprovalRequest?>(null) }
    LaunchedEffect(request) {
        if (request != null) {
            shown = request
        } else if (shown != null) {
            sheet.hide()
            shown = null
        }
    }
    val current = shown ?: return
    ModalBottomSheet(onDismissRequest = { onAnswer(false) }, sheetState = sheet, containerColor = NeuralSurface) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(title(current.kind)), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            val diff = current.diff
            if (diff != null) DiffView(diff, Modifier.weight(1f, fill = false))
            else Text(
                current.detail,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = TextPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(NeuralBackground)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.decline))
                }
                Button(onClick = { onAnswer(true) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(if (diff != null) R.string.apply else R.string.allow))
                }
            }
        }
    }
}

private fun title(kind: ApprovalRequest.Kind): Int = when (kind) {
    ApprovalRequest.Kind.EDIT -> R.string.approve_edit
    ApprovalRequest.Kind.COMMAND -> R.string.approve_command
    ApprovalRequest.Kind.GIT -> R.string.approve_git
    ApprovalRequest.Kind.GITHUB -> R.string.approve_github
    ApprovalRequest.Kind.CONNECTOR -> R.string.approve_connector
}

@Composable
private fun DiffView(diff: DiffHunk, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                diff.filePath, style = MaterialTheme.typography.bodySmall, color = ElectricBlue,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.diff_stats, diff.added, diff.removed),
                style = MaterialTheme.typography.labelSmall, color = TextSecondary,
            )
        }
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 460.dp).clip(RoundedCornerShape(8.dp)).background(NeuralBackground),
        ) {
            items(diff.hunks) { line -> DiffRow(line) }
        }
    }
}

@Composable
private fun DiffRow(line: DiffLine) {
    val (mark, color) = when (line.type) {
        DiffLineType.ADDITION -> "+" to MatrixGreen
        DiffLineType.DELETION -> "-" to PulsingRed
        DiffLineType.HEADER -> "⋯" to TextTertiary
        DiffLineType.UNCHANGED -> " " to TextSecondary
    }
    val changed = line.type == DiffLineType.ADDITION || line.type == DiffLineType.DELETION
    Row(Modifier.fillMaxWidth().background(if (changed) color.copy(alpha = 0.1f) else Color.Transparent).padding(horizontal = 6.dp)) {
        Text(
            (line.newLineNumber ?: line.oldLineNumber)?.toString().orEmpty(),
            style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier.width(36.dp),
        )
        Text(
            if (line.type == DiffLineType.HEADER) "$mark ${stringResource(R.string.diff_skipped, line.content)}" else "$mark ${line.content}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}
