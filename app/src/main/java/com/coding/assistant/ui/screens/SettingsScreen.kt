package com.coding.assistant.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.BuildConfig
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.MemoryFit
import com.coding.assistant.downloader.DeviceCompatChecker
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.components.DownloadProgress
import com.coding.assistant.ui.components.GitHubTokenDialog
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionCard
import com.coding.assistant.ui.components.SwitchRow
import com.coding.assistant.ui.components.ValueRow
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.components.rememberStorageRequest
import com.coding.assistant.ui.components.shortTokens
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TerminalAmber
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(app: MainApplication, onOpenModels: () -> Unit, onOpenConnectors: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_settings))
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModelSection(app, onOpenModels)
            PerformanceSection(app)
            AgentSection(app)
            InstructionsSection(app)
            ConnectionsSection(app, onOpenConnectors)
            StorageSection(app)
            SectionCard(stringResource(R.string.settings_about), Icons.Default.Info) {
                ValueRow(stringResource(R.string.version), BuildConfig.VERSION_NAME)
            }
        }
    }
}

@Composable
private fun ModelSection(app: MainApplication, onOpenModels: () -> Unit) {
    val selected by app.modelManager.selectedModel.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val present = remember(selected, download, engineState) { app.modelManager.isModelDownloaded(selected.fileName) }

    SectionCard(stringResource(R.string.settings_model), Icons.Default.Memory) {
        val (label, color) = when {
            engineState is LlamaEngine.EngineState.Ready -> R.string.model_loaded to MatrixGreen
            engineState is LlamaEngine.EngineState.Loading -> R.string.model_loading to TerminalAmber
            present -> R.string.model_not_loaded to TextTertiary
            else -> R.string.model_missing to PulsingRed
        }
        ValueRow(selected.name, stringResource(label), color)
        (engineState as? LlamaEngine.EngineState.Error)?.let { MessageBanner(it.message) }
        DownloadProgress(app)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenModels, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.browse_models)) }
            when {
                engineState is LlamaEngine.EngineState.Ready ->
                    OutlinedButton(onClick = app::unloadModel, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.unload_model)) }
                present -> Button(
                    onClick = app::loadModel, enabled = engineState !is LlamaEngine.EngineState.Loading, modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.load_model)) }
                !download.active -> Button(onClick = { app.modelManager.download(selected) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.model_download, fileSize(selected.totalBytes)))
                }
            }
        }
        val catalog by app.modelManager.catalog.collectAsStateWithLifecycle()
        val coder = remember(catalog) { app.modelManager.recommended() }
        if (coder.id != selected.id && !download.active) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.model_recommended), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                    Text(coder.name, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                }
                val ready = remember(coder, download) { app.modelManager.isModelDownloaded(coder.fileName) }
                TextButton(onClick = { if (ready) app.useModel(coder) else app.modelManager.download(coder) }) {
                    Text(if (ready) stringResource(R.string.model_use) else stringResource(R.string.model_download, fileSize(coder.totalBytes)))
                }
            }
        }
    }
}

private val contextChoices = listOf(0, 4096, 8192, 16384, 32768)

@Composable
private fun PerformanceSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val device = remember { DeviceCompatChecker(app).getCapabilities() }
    val loaded = engineState is LlamaEngine.EngineState.Ready

    SectionCard(stringResource(R.string.settings_performance), Icons.Default.Speed) {
        SwitchRow(
            stringResource(R.string.use_npu), checked = settings.allowNpu && device.isSnapdragon, enabled = device.isSnapdragon,
            help = if (device.isSnapdragon) null else stringResource(R.string.npu_unavailable),
            onChange = { on ->
                app.settings.update { it.copy(allowNpu = on) }
                app.engine.allowNpu = on
                app.reloadModel()
            },
        )
        Text(stringResource(R.string.context_size), style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            contextChoices.forEach { size ->
                FilterChip(
                    selected = settings.contextLimit == size,
                    onClick = {
                        if (settings.contextLimit != size) {
                            app.settings.update { it.copy(contextLimit = size) }
                            app.engine.contextLimit = size
                            app.reloadModel()
                        }
                    },
                    label = { Text(if (size == 0) stringResource(R.string.context_auto) else shortTokens(size)) },
                )
            }
        }
        if (loaded) {
            val plan = app.engine.lastPlan
            ValueRow(stringResource(R.string.running_on), app.engine.activeBackend)
            ValueRow(stringResource(R.string.context_active), stringResource(R.string.context_tokens, shortTokens(app.engine.contextTokens)))
            if (settings.contextLimit > app.engine.contextTokens) {
                Text(stringResource(R.string.context_reduced), style = MaterialTheme.typography.bodySmall, color = TerminalAmber)
            }
            ValueRow(
                stringResource(R.string.memory_mode),
                stringResource(if (plan?.fit == MemoryFit.PAGED) R.string.memory_paged else R.string.memory_comfortable),
            )
        }
    }
}

@Composable
private fun AgentSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    SectionCard(stringResource(R.string.settings_agent), Icons.Default.SmartToy) {
        SwitchRow(stringResource(R.string.ask_before_edits), settings.askBeforeEdits, { on -> app.settings.update { it.copy(askBeforeEdits = on) } })
        SwitchRow(stringResource(R.string.auto_commit), settings.autoCommit, { on -> app.settings.update { it.copy(autoCommit = on) } })
        SwitchRow(
            stringResource(R.string.sandbox_mode), settings.sandbox, { on -> app.settings.update { it.copy(sandbox = on) } },
            help = stringResource(R.string.sandbox_help),
        )
    }
}

@Composable
private fun InstructionsSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf(settings.customInstructions) }
    SectionCard(stringResource(R.string.settings_instructions), Icons.Default.Edit) {
        OutlinedTextField(
            value = text, onValueChange = { text = it }, textStyle = MaterialTheme.typography.bodyMedium,
            placeholder = { Text(stringResource(R.string.instructions_hint), color = TextTertiary) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
        )
        if (text.trim() != settings.customInstructions) {
            Button(onClick = { app.settings.update { it.copy(customInstructions = text.trim()) } }) { Text(stringResource(R.string.save)) }
        }
    }
}

@Composable
private fun ConnectionsSection(app: MainApplication, onOpenConnectors: () -> Unit) {
    val hasToken by app.gitCredentialManager.hasToken.collectAsStateWithLifecycle()
    val connectors by app.connectors.connectors.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    SectionCard(stringResource(R.string.settings_connections), Icons.Default.Hub) {
        LinkRow(
            stringResource(R.string.github_token),
            stringResource(if (hasToken) R.string.connected else R.string.not_connected),
        ) { editing = true }
        val active = connectors.count { it.enabled }
        LinkRow(stringResource(R.string.connectors), pluralStringResource(R.plurals.connectors_active, active, active), onOpenConnectors)
    }
    if (editing) GitHubTokenDialog(app) { editing = false }
}

@Composable
private fun LinkRow(label: String, value: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
            Text(value, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        TextButton(onClick = onClick) { Text(stringResource(R.string.change)) }
    }
}

@Composable
private fun StorageSection(app: MainApplication) {
    val status by app.permissionManager.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val request = rememberStorageRequest(app.permissionManager) { failed = !it }
    SectionCard(stringResource(R.string.settings_storage), Icons.Default.Storage) {
        ValueRow(
            stringResource(R.string.settings_storage),
            stringResource(if (status.storageGranted) R.string.storage_granted else R.string.storage_denied),
            if (status.storageGranted) MatrixGreen else TerminalAmber,
        )
        if (!status.storageGranted) {
            Button(onClick = request) { Text(stringResource(R.string.grant)) }
            if (status.canAutoGrant) {
                OutlinedButton(onClick = { scope.launch { failed = !app.permissionManager.autoGrant() } }) {
                    Text(stringResource(R.string.grant_auto))
                }
            }
            if (failed) MessageBanner(stringResource(R.string.grant_failed), onDismiss = { failed = false })
        }
    }
}
