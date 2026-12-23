package com.coding.assistant.ui.screens

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.AgentService
import com.coding.assistant.connectors.Auth
import com.coding.assistant.connectors.Connector
import com.coding.assistant.connectors.ConnectorCatalog
import com.coding.assistant.connectors.ConnectorError
import com.coding.assistant.connectors.ConnectorManager
import com.coding.assistant.connectors.McpClient
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.AppSwitch
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.TextPrompt
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Attempt {
    data object Running : Attempt
    data class Failed(val message: String) : Attempt
}

@Composable
fun ConnectorsScreen(app: MainApplication, onBack: () -> Unit) {
    val manager = app.connectors
    val context = LocalContext.current
    val signedInPage = signedInPage()
    var googleFor by remember { mutableStateOf<Connector?>(null) }
    val connectors by manager.connectors.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val attempts = remember { mutableStateMapOf<String, Attempt>() }
    val jobs = remember { HashMap<String, Job>() }
    var tokenFor by remember { mutableStateOf<Connector?>(null) }
    var adding by remember { mutableStateOf(false) }

    fun signIn(connector: Connector) {
        if (connector.auth == Auth.GOOGLE && manager.googleClientId == null) {
            googleFor = connector
            return
        }
        attempts.filterValues { it == Attempt.Running }.keys.toList().forEach { jobs.remove(it)?.cancel(); attempts.remove(it) }
        attempts[connector.id] = Attempt.Running
        AgentService.start(app)
        jobs[connector.id] = scope.launch {
            val error = manager.signIn(connector.id, signedInPage) { url ->
                withContext(Dispatchers.Main) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }.exceptionOrNull()
            if (error == null) attempts.remove(connector.id) else attempts[connector.id] = Attempt.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    fun enable(id: String) {
        attempts[id] = Attempt.Running
        scope.launch {
            val result = manager.enable(id)
            val error = result.exceptionOrNull()
            val connector = manager.connectors.value.firstOrNull { it.id == id }
            if (error is McpClient.Refused && connector != null && !manager.hasToken(id)) signIn(connector)
            else if (error == null) attempts.remove(id) else attempts[id] = Attempt.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.connectors), onBack) {
            IconTile(Icons.Default.Add, stringResource(R.string.connector_custom), { adding = true })
        }
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.connectors_intro), style = MaterialTheme.typography.bodySmall, color = TextTertiary, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)) }
            items(connectors, key = { it.id }) { connector ->
                ConnectorRow(
                    connector = connector,
                    attempt = attempts[connector.id],
                    onToggle = { on ->
                        when {
                            !on -> manager.disable(connector.id)
                            manager.hasToken(connector.id) || manager.signedIn(connector.id) -> enable(connector.id)
                            connector.auth == Auth.TOKEN -> tokenFor = connector
                            connector.auth != Auth.NONE -> signIn(connector)
                            else -> enable(connector.id)
                        }
                    },
                    signedIn = manager.signedIn(connector.id),
                    onToken = { if (connector.auth == Auth.GOOGLE) googleFor = connector else tokenFor = connector },
                    onSignOut = { manager.signOut(connector.id) },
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
                if (token.isBlank() && connector.auth != Auth.NONE) manager.disable(connector.id) else enable(connector.id)
            },
            onDismiss = { tokenFor = null },
            secret = true,
            allowEmpty = manager.hasToken(connector.id),
        )
    }
    googleFor?.let { connector ->
        GoogleSetup(
            onOpen = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ConnectorCatalog.GOOGLE_SETUP))) },
            onSave = { id, secret ->
                manager.setGoogleClient(id, secret)
                googleFor = null
                signIn(connector)
            },
            onDismiss = { googleFor = null },
        )
    }
    if (adding) AddConnectorDialog(manager, onAdded = ::enable, onDismiss = { adding = false })
}

@Composable
private fun ConnectorRow(
    connector: Connector,
    attempt: Attempt?,
    signedIn: Boolean,
    onToggle: (Boolean) -> Unit,
    onToken: () -> Unit,
    onSignOut: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier,
) {
    AppCard(modifier, selected = connector.enabled) {
        Column(Modifier.padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(connector.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        connector.summary.replaceFirstChar(Char::titlecase).ifBlank { connector.url }, style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                    )
                    if (connector.enabled) {
                        val count = connector.toolNames.size
                        Text(
                            pluralStringResource(R.plurals.connector_tools, count, count),
                            style = MaterialTheme.typography.labelMedium, color = Good,
                        )
                    }
                }
                if (signedIn) RowButton(Icons.AutoMirrored.Filled.Logout, R.string.sign_out, onSignOut)
                else if (connector.auth != Auth.NONE || connector.custom) RowButton(Icons.Default.Key, R.string.connector_token, onToken)
                if (connector.custom) RowButton(Icons.Default.Delete, R.string.delete, onRemove)
                if (attempt == Attempt.Running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else AppSwitch(connector.enabled, onToggle)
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
private fun signedInPage(): String {
    val done = stringResource(R.string.signed_in)
    val back = stringResource(R.string.back_to_app)
    return "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width'><title>VibeCoder</title></head>" +
        "<body style='font-family:sans-serif;background:#08090b;color:#fff;text-align:center;padding-top:30vh'><h2>$done</h2>" +
        "<p><a style='display:inline-block;padding:14px 28px;border-radius:12px;background:#1a9dff;color:#000;text-decoration:none' " +
        "href='vibecoder://signed-in'>$back</a></p></body></html>"
}

@Composable
private fun GoogleSetup(onOpen: () -> Unit, onSave: (id: String, secret: String) -> Unit, onDismiss: () -> Unit) {
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardSurface,
        title = { Text(stringResource(R.string.google_setup)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.google_setup_steps), style = MaterialTheme.typography.bodyMedium)
                AppButton(stringResource(R.string.google_setup_open), onOpen, Modifier.fillMaxWidth(), primary = false)
                OutlinedTextField(id, { id = it.trim() }, label = { Text(stringResource(R.string.google_client_id)) }, singleLine = true)
                OutlinedTextField(
                    secret, { secret = it.trim() }, label = { Text(stringResource(R.string.google_client_secret)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(id, secret) }, enabled = id.endsWith(GOOGLE_CLIENT) && secret.isNotEmpty()) { Text(stringResource(R.string.sign_in)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val GOOGLE_CLIENT = ".apps.googleusercontent.com"

@Composable
private fun AddConnectorDialog(manager: ConnectorManager, onAdded: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<ConnectorError?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardSurface,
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
                    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = Danger)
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
