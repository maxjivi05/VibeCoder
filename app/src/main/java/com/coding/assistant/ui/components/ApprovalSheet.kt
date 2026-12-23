package com.coding.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.ApprovalRequest
import com.coding.assistant.agent.DiffHunk
import com.coding.assistant.agent.DiffLine
import com.coding.assistant.agent.DiffLineType
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.AppBackground
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.CodeStyle
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalSheet(request: ApprovalRequest?, onAnswer: (Boolean) -> Unit) {
    var shown by remember { mutableStateOf<ApprovalRequest?>(null) }
    LaunchedEffect(request) { if (shown == null) shown = request }
    val current = shown ?: return
    key(current.id) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        LaunchedEffect(request) {
            if (request?.id != current.id) {
                sheet.hide()
                shown = request
            }
        }
        RequestSheet(current, sheet, onAnswer)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RequestSheet(current: ApprovalRequest, sheet: SheetState, onAnswer: (Boolean) -> Unit) {
    ModalBottomSheet(onDismissRequest = { onAnswer(false) }, sheetState = sheet, containerColor = CardSurface) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(title(current.kind)), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            val diff = current.diff
            if (diff != null) DiffView(diff, Modifier.weight(1f, fill = false))
            else Text(
                current.detail,
                style = CodeStyle,
                color = TextPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 360.dp)
                    .clip(ControlShape).border(1.dp, Line, ControlShape)
                    .background(AppBackground)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppButton(stringResource(R.string.decline), { onAnswer(false) }, Modifier.weight(1f), primary = false)
                AppButton(stringResource(if (diff != null) R.string.apply else R.string.allow), { onAnswer(true) }, Modifier.weight(1f))
            }
        }
    }
}

private fun title(kind: ApprovalRequest.Kind): Int = when (kind) {
    ApprovalRequest.Kind.EDIT -> R.string.approve_edit
    ApprovalRequest.Kind.COMMAND -> R.string.approve_command
    ApprovalRequest.Kind.GIT -> R.string.approve_git
    ApprovalRequest.Kind.GITHUB -> R.string.approve_github
    ApprovalRequest.Kind.ONLINE -> R.string.approve_online
    ApprovalRequest.Kind.CONNECTOR -> R.string.approve_connector
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangesSheet(changes: List<DiffHunk>, onOpen: (path: String, folder: Boolean) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = CardSurface,
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(changes) { DiffView(it, onOpen = onOpen) }
        }
    }
}

@Composable
private fun DiffView(diff: DiffHunk, modifier: Modifier = Modifier, onOpen: ((path: String, folder: Boolean) -> Unit)? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                diff.filePath, style = MaterialTheme.typography.bodySmall, color = Accent,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.diff_stats, diff.added, diff.removed),
                style = MaterialTheme.typography.labelSmall, color = TextSecondary,
            )
        }
        if (onOpen != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppButton(
                    stringResource(R.string.open), { onOpen(diff.filePath, false) }, Modifier.weight(1f),
                    icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                )
                AppButton(
                    stringResource(R.string.folder), { onOpen(diff.filePath, true) }, Modifier.weight(1f),
                    primary = false, icon = Icons.Default.Folder,
                )
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 460.dp).clip(ControlShape).border(1.dp, Line, ControlShape).background(AppBackground),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(diff.hunks) { line -> DiffRow(line) }
        }
    }
}

@Composable
private fun DiffRow(line: DiffLine) {
    val (mark, color) = when (line.type) {
        DiffLineType.ADDITION -> "+" to Good
        DiffLineType.DELETION -> "-" to Danger
        DiffLineType.HEADER -> "⋯" to TextTertiary
        DiffLineType.UNCHANGED -> " " to TextSecondary
    }
    val changed = line.type == DiffLineType.ADDITION || line.type == DiffLineType.DELETION
    Row(Modifier.fillMaxWidth().background(if (changed) color.copy(alpha = 0.1f) else Color.Transparent).padding(horizontal = 10.dp)) {
        Text(
            (line.newLineNumber ?: line.oldLineNumber)?.toString().orEmpty(),
            style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier.width(36.dp),
        )
        Text(
            if (line.type == DiffLineType.HEADER) {
                val skipped = line.content.toIntOrNull() ?: 0
                "$mark ${pluralStringResource(R.plurals.diff_skipped, skipped, skipped)}"
            } else "$mark ${line.content}",
            style = CodeStyle,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}
