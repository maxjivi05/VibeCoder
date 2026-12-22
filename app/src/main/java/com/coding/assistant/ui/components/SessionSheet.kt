package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.AgentLoop
import com.coding.assistant.db.SessionEntity
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextTertiary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionSheet(sessions: List<SessionEntity>, currentId: String, agent: AgentLoop, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf<SessionEntity?>(null) }
    var deleting by remember { mutableStateOf<SessionEntity?>(null) }

    fun leave(action: () -> Unit) {
        action()
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = NeuralSurface) {
        val (active, archived) = sessions.partition { it.status == "active" }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilledTonalButton(onClick = { leave(agent::startNewSession) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.new_session), modifier = Modifier.padding(start = 6.dp))
                }
            }

            fun LazyListScope.rows(list: List<SessionEntity>) = items(list, key = { it.sessionId }) { row ->
                SessionRow(
                    row, row.sessionId == currentId,
                    onOpen = { leave { agent.switchToSession(row.sessionId) } },
                    onRename = { renaming = row },
                    onArchive = if (row.status == "active") ({ agent.closeSession(row.sessionId) }) else null,
                    onDelete = { deleting = row },
                    modifier = Modifier.animateItem(),
                )
            }
            rows(active)
            if (archived.isNotEmpty()) {
                item(key = "archived") {
                    Text(
                        stringResource(R.string.archived_sessions), style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary, modifier = Modifier.padding(top = 8.dp),
                    )
                }
                rows(archived)
            }
        }
    }

    renaming?.let { row ->
        TextPrompt(
            title = stringResource(R.string.rename), initial = row.displayName, confirm = stringResource(R.string.save),
            onConfirm = { agent.renameSession(row.sessionId, it) }, onDismiss = { renaming = null },
        )
    }
    deleting?.let { row ->
        ConfirmDialog(
            stringResource(R.string.delete_session_confirm, row.displayName), stringResource(R.string.delete),
            onConfirm = { agent.deleteSession(row.sessionId) }, onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun SessionRow(
    row: SessionEntity,
    current: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onArchive: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        onClick = onOpen,
        color = if (current) MatrixGreen.copy(alpha = 0.12f) else NeuralSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    row.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (current) MatrixGreen else TextPrimary,
                )
                val count = pluralStringResource(R.plurals.message_count, row.messageCount, row.messageCount)
                Text(
                    listOf(count, row.linkedWorkspace).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            RowAction(Icons.Default.Edit, R.string.rename, onRename)
            if (onArchive != null) RowAction(Icons.Default.Archive, R.string.archive, onArchive)
            RowAction(Icons.Default.Delete, R.string.delete, onDelete)
        }
    }
}

@Composable
private fun RowAction(icon: ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = stringResource(label), tint = TextTertiary, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun TextPrompt(
    title: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    label: String? = null,
    help: String? = null,
    secret: Boolean = false,
    allowEmpty: Boolean = false,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeuralSurface,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (help != null) Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = label?.let { { Text(it) } },
                    visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                    else androidx.compose.ui.text.input.VisualTransformation.None,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm(text) }, enabled = allowEmpty || text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
