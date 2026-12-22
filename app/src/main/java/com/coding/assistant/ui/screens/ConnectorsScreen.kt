package com.coding.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.R
import com.coding.assistant.connectors.Connector
import com.coding.assistant.connectors.ConnectorError
import com.coding.assistant.connectors.ConnectorManager
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.TextPrompt
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import kotlinx.coroutines.launch

private sealed interface Attempt {
    data object Running : Attempt
    data class Failed(val message: String) : Attempt
}

@Composable
fun ConnectorsScreen(manager: ConnectorManager, onBack: () -> Unit) {
    val connectors by manager.connectors.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val attempts = remember { mutableStateMapOf<String, Attempt>() }
    var tokenFor by remember { mutableStateOf<Connector?>(null) }
    var adding by remember { mutableStateOf(false) }

    fun enable(id: String) {
        attempts[id] = Attempt.Running
        scope.launch {
            val result = manager.enable(id)
            val error = result.exceptionOrNull()
            if (error == null) attempts.remove(id) else attempts[id] = Attempt.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.connectors), onBack) {
            IconButton(onClick = { adding = true }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.connector_custom), tint = MatrixGreen)
            }
        }
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.connectors_intro), style = MaterialTheme.typography.bodySmall, color = TextTertiary) }
            items(connectors, key = { it.id }) { connector ->
                ConnectorRow(
                    connector = connector,
                    attempt = attempts[connector.id],
                    onToggle = { on ->
                        when {
                            !on -> manager.disable(connector.id)
                            connector.needsToken && !manager.hasToken(connector.id) -> tokenFor = connector
                            else -> enable(connector.id)
                        }
                    },
                    onToken = { tokenFor = connector },
                    onRemove = { manager.remove(connector.id) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }

    tokenFor?.let { connector ->
        TextPrompt(
            title = stringResource(R.string.connector_token_for, connector.name),
            initial = "",
            confirm = stringResource(R.string.save),
            onConfirm = { token ->
                manager.setToken(connector.id, token)
                if (token.isBlank() && connector.needsToken) manager.disable(connector.id) else enable(connector.id)
            },
            onDismiss = { tokenFor = null },
            secret = true,
            allowEmpty = manager.hasToken(connector.id),
        )
    }
    if (adding) AddConnectorDialog(manager, onAdded = ::enable, onDismiss = { adding = false })
}

@Composable
private fun ConnectorRow(
    connector: Connector,
    attempt: Attempt?,
    onToggle: (Boolean) -> Unit,
    onToken: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier,
) {
    Surface(color = NeuralSurface, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(connector.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        connector.summary.ifBlank { connector.url }, style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                    )
                    if (connector.enabled) {
                        val count = connector.toolNames.size
                        Text(
                            pluralStringResource(R.plurals.connector_tools, count, count),
                            style = MaterialTheme.typography.labelSmall, color = MatrixGreen,
                        )
                    }
                }
                if (connector.needsToken || connector.custom) RowButton(Icons.Default.Key, R.string.connector_token, onToken)
                if (connector.custom) RowButton(Icons.Default.Delete, R.string.delete, onRemove)
                if (attempt == Attempt.Running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else Switch(checked = connector.enabled, onCheckedChange = onToggle)
            }
            if (attempt is Attempt.Failed) MessageBanner(stringResource(R.string.connector_failed, attempt.message))
        }
    }
}

@Composable
private fun RowButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = stringResource(label), tint = TextTertiary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun AddConnectorDialog(manager: ConnectorManager, onAdded: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<ConnectorError?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeuralSurface,
        title = { Text(stringResource(R.string.connector_custom)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.connector_name)) }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.connector_url)) }, singleLine = true)
                OutlinedTextField(
                    token, { token = it }, label = { Text(stringResource(R.string.connector_token)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                error?.let {
                    val text = if (it == ConnectorError.DUPLICATE) R.string.connector_duplicate else R.string.connector_invalid_url
                    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = PulsingRed)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = manager.addCustom(name, url, token)
                if (error == null) {
                    onAdded(manager.connectors.value.last().id)
                    onDismiss()
                }
            }) { Text(stringResource(R.string.add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
