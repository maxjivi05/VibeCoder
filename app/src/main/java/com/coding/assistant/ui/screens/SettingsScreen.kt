package com.coding.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.BuildConfig
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ai.CrashReport
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.MemoryFit
import com.coding.assistant.ai.NpuStatus
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.DownloadProgress
import com.coding.assistant.ui.components.GitHubTokenDialog
import com.coding.assistant.ui.components.LinkRow
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ModelStats
import com.coding.assistant.ui.components.RowDivider
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.Section
import com.coding.assistant.ui.components.SectionLabel
import com.coding.assistant.ui.components.SegmentedControl
import com.coding.assistant.ui.components.StatusDot
import com.coding.assistant.ui.components.SwitchRow
import com.coding.assistant.ui.components.Tag
import com.coding.assistant.ui.components.ValueRow
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.components.rememberStorageRequest
import com.coding.assistant.ui.components.shortTokens
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CardShape
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning
import com.coding.assistant.voice.SpeechModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
fun SettingsScreen(app: MainApplication, onOpenModels: () -> Unit, onOpenConnectors: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_settings))
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            ModelSection(app, onOpenModels)
            PerformanceSection(app)
            SpeechSection(app)
            AgentSection(app)
            InstructionsSection(app)
            ConnectionsSection(app, onOpenConnectors)
            StorageSection(app)
            Section(stringResource(R.string.settings_about)) {
                ValueRow(stringResource(R.string.version), BuildConfig.VERSION_NAME)
                LastCrash()
            }
        }
    }
}

@Composable
private fun LastCrash() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val report by produceState<String?>(null) { value = withContext(Dispatchers.IO) { CrashReport.latest(context) } }
    var open by rememberSaveable { mutableStateOf(false) }
    val text = report ?: return
    RowDivider()
    LinkRow(
        Icons.Default.BugReport, stringResource(R.string.last_crash), text.lineSequence().first(),
        onClick = {
            open = !open
            clipboard.setText(AnnotatedString(text))
        },
    )
    AnimatedVisibility(open) {
        Text(
            text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = TextSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
    }
}

@Composable
private fun ModelSection(app: MainApplication, onOpenModels: () -> Unit) {
    val selected by app.modelManager.selectedModel.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val catalog by app.modelManager.catalog.collectAsStateWithLifecycle()
    val speeds by app.modelSpeed.profile.collectAsStateWithLifecycle()
    val best = remember(catalog, speeds) { app.modelManager.recommended() }
    LaunchedEffect(Unit) { app.measureChip() }
    val present = remember(selected, download, engineState) { app.modelManager.isModelDownloaded(selected.fileName) }

    Section(stringResource(R.string.settings_model)) {
        val (label, color) = when {
            engineState is LlamaEngine.EngineState.Ready -> R.string.model_loaded to Good
            engineState is LlamaEngine.EngineState.Loading -> R.string.model_loading to Warning
            present -> R.string.model_not_loaded to TextTertiary
            else -> R.string.model_missing to TextTertiary
        }
        Column(Modifier.padding(16.dp).animateContentSize(Motion.standard()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (selected.id == best.id) Tag(stringResource(R.string.model_recommended), Accent)
                Text(selected.name, style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(color)
                    Text(
                        stringResource(label) + "  ·  " + fileSize(selected.totalBytes),
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                    )
                }
            }
            ModelStats(selected, catalog.facts[selected.id], speeds.speedOf(selected))
            (engineState as? LlamaEngine.EngineState.Error)?.let { MessageBanner(it.message) }
            DownloadProgress(app)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppButton(stringResource(R.string.browse_models), onOpenModels, Modifier.weight(1f), primary = false)
                when {
                    engineState is LlamaEngine.EngineState.Ready ->
                        AppButton(stringResource(R.string.unload_model), app::unloadModel, Modifier.weight(1f), primary = false)
                    present -> AppButton(
                        stringResource(R.string.load_model), app::loadModel, Modifier.weight(1f),
                        enabled = engineState !is LlamaEngine.EngineState.Loading,
                    )
                    !download.active -> AppButton(
                        stringResource(R.string.model_download), { app.modelManager.download(selected) }, Modifier.weight(1f),
                        icon = Icons.Default.Download,
                    )
                }
            }
        }
        if (best.id != selected.id && !download.active) {
            RowDivider()
            LinkRow(Icons.Default.AutoAwesome, best.name, stringResource(R.string.model_recommended), onOpenModels)
        }
    }
}

private val contextChoices = listOf(0, 4096, 8192, 16384, 32768, 65536)

@Composable
private fun PerformanceSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val device = app.device

    Section(stringResource(R.string.settings_performance)) {
        SwitchRow(
            stringResource(R.string.use_npu), checked = settings.allowNpu && device.isSnapdragon, enabled = device.isSnapdragon,
            help = if (device.isSnapdragon) null else stringResource(R.string.npu_unavailable),
            onChange = { on ->
                app.taskGuard.run {
                    app.settings.update { it.copy(allowNpu = on) }
                    app.engine.allowNpu = on
                    if (on) {
                        app.engine.retryNpu()
                        app.media.retryNpu()
                    }
                    app.reloadModel()
                }
            },
        )
        RowDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.context_size), style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
            SegmentedControl(
                contextChoices, settings.contextLimit,
                label = { if (it == 0) stringResource(R.string.context_auto) else shortTokens(it) },
                onSelect = { size ->
                    app.taskGuard.run {
                        app.settings.update { it.copy(contextLimit = size) }
                        app.engine.contextLimit = size
                        app.reloadModel()
                    }
                },
            )
        }
        if (engineState is LlamaEngine.EngineState.Ready) {
            RowDivider()
            ValueRow(stringResource(R.string.running_on), app.engine.activeBackend)
            val reason = when (app.engine.npuStatus) {
                NpuStatus.NOT_FOUND -> R.string.npu_not_found
                NpuStatus.NO_ROOM -> R.string.npu_no_room
                NpuStatus.FAILED -> R.string.npu_failed
                NpuStatus.CRASHED -> R.string.npu_crashed
                NpuStatus.SHARED -> R.string.npu_shared
                NpuStatus.IN_USE, NpuStatus.OFF -> null
            }
            if (reason != null && device.isSnapdragon) {
                val detail = app.engine.npuError.takeIf { app.engine.npuStatus in listOf(NpuStatus.NOT_FOUND, NpuStatus.FAILED) }
                Text(
                    listOfNotNull(stringResource(reason), detail?.takeIf { it.isNotEmpty() }).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall, color = Warning,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }
            RowDivider()
            ValueRow(stringResource(R.string.context_active), stringResource(R.string.context_tokens, shortTokens(app.engine.contextTokens)))
            if (settings.contextLimit > app.engine.contextTokens) {
                Text(
                    stringResource(R.string.context_reduced), style = MaterialTheme.typography.bodySmall, color = Warning,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }
            RowDivider()
            val fit = app.engine.lastPlan?.fit
            val paged = fit == MemoryFit.PAGED
            ValueRow(
                stringResource(R.string.memory_mode),
                stringResource(
                    when (fit) {
                        MemoryFit.PAGED -> R.string.memory_paged
                        MemoryFit.TIGHT -> R.string.memory_tight
                        else -> R.string.memory_comfortable
                    },
                ),
                if (paged) Warning else TextSecondary,
            )
        }
    }
}

@Composable
private fun SpeechSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val chosen = settings.speechModel
    var deleted by remember { mutableIntStateOf(0) }
    val present = remember(chosen, download.active, deleted) { app.transcriber.installed(chosen) }
    Section(stringResource(R.string.settings_speech)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SegmentedControl(
                SpeechModel.entries, chosen, label = { stringResource(it.label) },
                onSelect = { choice -> app.settings.update { it.copy(speechModel = choice) } },
            )
            if (download.fileName == chosen.fileName) DownloadProgress(app)
            when {
                present -> AppButton(
                    stringResource(R.string.speech_delete, fileSize(chosen.bytes)), { app.transcriber.delete(chosen); deleted++ },
                    Modifier.fillMaxWidth(), primary = false,
                )
                !download.active -> AppButton(
                    stringResource(R.string.speech_download, fileSize(chosen.bytes)), { app.transcriber.startDownload(chosen) },
                    Modifier.fillMaxWidth(), icon = Icons.Default.Download,
                )
            }
        }
    }
}

@Composable
private fun AgentSection(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    Section(stringResource(R.string.settings_agent)) {
        SwitchRow(stringResource(R.string.ask_before_edits), settings.askBeforeEdits, { on -> app.settings.update { it.copy(askBeforeEdits = on) } })
        RowDivider()
        SwitchRow(stringResource(R.string.auto_commit), settings.autoCommit, { on -> app.settings.update { it.copy(autoCommit = on) } })
        RowDivider()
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel(stringResource(R.string.settings_instructions))
        OutlinedTextField(
            value = text, onValueChange = { text = it }, textStyle = MaterialTheme.typography.bodyMedium,
            placeholder = { Text(stringResource(R.string.instructions_hint), color = TextTertiary) }, shape = CardShape,
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = CardSurface, focusedContainerColor = CardSurface, unfocusedBorderColor = Line,
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp),
        )
        AnimatedVisibility(text.trim() != settings.customInstructions) {
            AppButton(
                stringResource(R.string.save), { app.settings.update { it.copy(customInstructions = text.trim()) } }, Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ConnectionsSection(app: MainApplication, onOpenConnectors: () -> Unit) {
    val hasToken by app.gitCredentialManager.hasToken.collectAsStateWithLifecycle()
    val connectors by app.connectors.connectors.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    Section(stringResource(R.string.settings_connections)) {
        LinkRow(
            Icons.Default.Key, stringResource(R.string.github_token),
            stringResource(if (hasToken) R.string.connected else R.string.not_connected), { editing = true },
            dot = if (hasToken) Good else TextTertiary,
        )
        RowDivider()
        val active = connectors.count { it.enabled }
        LinkRow(
            Icons.Default.Hub, stringResource(R.string.connectors),
            pluralStringResource(R.plurals.connectors_active, active, active), onOpenConnectors,
            dot = if (active > 0) Good else TextTertiary,
        )
    }
    if (editing) GitHubTokenDialog(app) { editing = false }
}

@Composable
private fun StorageSection(app: MainApplication) {
    val status by app.permissionManager.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val request = rememberStorageRequest(app.permissionManager) { failed = !it }
    Section(stringResource(R.string.settings_storage)) {
        ValueRow(
            stringResource(R.string.storage_scope),
            stringResource(if (status.storageGranted) R.string.storage_granted else R.string.storage_denied),
            if (status.storageGranted) Good else Warning,
        )
        if (!status.storageGranted) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AppButton(stringResource(R.string.grant), request, Modifier.fillMaxWidth())
                if (status.canAutoGrant) {
                    AppButton(
                        stringResource(R.string.grant_auto), { scope.launch { failed = !app.permissionManager.autoGrant() } },
                        Modifier.fillMaxWidth(), primary = false,
                    )
                }
                if (failed) MessageBanner(stringResource(R.string.grant_failed), onDismiss = { failed = false })
            }
        }
    }
}
