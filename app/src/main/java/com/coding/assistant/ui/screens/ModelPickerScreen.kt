package com.coding.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.R
import com.coding.assistant.downloader.CatalogModel
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.downloader.ModelFacts
import com.coding.assistant.downloader.ModelRanking
import com.coding.assistant.downloader.RankGoal
import com.coding.assistant.downloader.Speed
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.DownloadProgress
import com.coding.assistant.ui.components.EffortControl
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.MediaModels
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ModelCategory
import com.coding.assistant.ui.components.ModelStats
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionLabel
import com.coding.assistant.ui.components.SegmentedControl
import com.coding.assistant.ui.components.StatusDot
import com.coding.assistant.ui.components.Tag
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning
import kotlinx.coroutines.launch

@Composable
fun ModelPickerScreen(
    app: MainApplication, category: ModelCategory, onCategory: (ModelCategory) -> Unit, onBack: () -> Unit, onChosen: () -> Unit,
) {
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val manager = app.modelManager
    val imported by manager.imported.collectAsStateWithLifecycle()
    val queued by ModelDownloadService.queued.collectAsStateWithLifecycle()
    val importing by manager.importState.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val device = app.device
    var query by rememberSaveable { mutableStateOf("") }
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<CatalogModel?>(null) }
    var revision by remember { mutableIntStateOf(0) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.scope.launch { manager.importModel(uri) }
    }

    val catalog by manager.catalog.collectAsStateWithLifecycle()
    val scanning by manager.scanning.collectAsStateWithLifecycle()
    val speeds by app.modelSpeed.profile.collectAsStateWithLifecycle()
    var goal by rememberSaveable { mutableStateOf(RankGoal.BEST) }
    val list = rememberLazyListState()
    val chip = remember(speeds) { app.chip() }
    LaunchedEffect(Unit) { app.measureChip() }
    LaunchedEffect(Unit) { manager.scanForModels(force = false) }

    val ranked = remember(catalog, goal, chip) {
        Snapshot.withoutReadObservation {
            if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
        }
        ModelRanking.sorted(catalog.models, chip, goal, catalog.facts)
    }
    val top = ranked.firstOrNull(device::canRun)
    val models = remember(query, family, ranked) {
        ranked.filter {
            (family == null || it.family == family) &&
                (query.isBlank() || it.name.contains(query.trim(), true) || it.description.contains(query.trim(), true))
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.models_title), onBack) {
            if (category != ModelCategory.CODING) return@ScreenHeader
            if (scanning) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                IconTile(Icons.Default.Refresh, stringResource(R.string.models_scan), { app.scope.launch { manager.scanForModels(force = true) } })
            }
            IconTile(Icons.Default.FileOpen, stringResource(R.string.model_import), { importer.launch(arrayOf("*/*")) })
        }
        val categories = remember { ModelCategory.available(app.media.kinds) }
        if (categories.size > 1) {
            SegmentedControl(
                categories, category, label = { stringResource(it.label) }, onSelect = onCategory,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp),
            )
        }
        if (category == ModelCategory.CODING) {
            OutlinedTextField(
                value = query, onValueChange = { query = it; list.requestScrollToItem(0) }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextTertiary) },
                placeholder = { Text(stringResource(R.string.models_search), color = TextTertiary) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(family == null, { family = null; list.requestScrollToItem(0) }, { Text(stringResource(R.string.models_all)) }) }
                items(catalog.models.map { it.family }.distinct()) { name ->
                    FilterChip(family == name, { family = if (family == name) null else name; list.requestScrollToItem(0) }, { Text(name) })
                }
            }
        }
        SegmentedControl(
            RankGoal.entries, goal,
            label = {
                stringResource(
                    when (it) {
                        RankGoal.BEST -> R.string.models_best
                        RankGoal.FASTEST -> R.string.models_fastest
                        RankGoal.CAPABLE -> R.string.models_capable
                    },
                )
            },
            onSelect = { goal = it; list.requestScrollToItem(0) }, modifier = Modifier.padding(horizontal = 16.dp),
        )
        DownloadProgress(app, Modifier.padding(horizontal = 16.dp))
        if (category != ModelCategory.CODING) {
            MediaModels(app, category.kinds.filter(app.media::supports), goal)
            return@Column
        }
        LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(stringResource(R.string.effort))
                    EffortControl(settings.effort, { effort -> app.settings.update { it.copy(effort = effort) } })
                    SectionLabel(stringResource(R.string.models_title), Modifier.padding(top = 6.dp))
                }
            }
            catalog.error?.let { item { MessageBanner(stringResource(R.string.models_scan_failed, it)) } }
            if (imported.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.models_imported)) }
            }
            items(imported + models, key = { it.id }) { model ->
                val present = remember(model, download, revision, importing.isImporting) { manager.isModelDownloaded(model.fileName) }
                val partial = remember(model, download, revision) { manager.hasPartialFiles(model) }
                val downloading = download.active && download.group == model.hfRepo && download.fileName in listOf(model.fileName, model.mmprojFile)
                val open = app.engine.currentModelPath == manager.getModelFile(model.fileName).absolutePath
                ModelRow(
                    model = model,
                    facts = catalog.facts[model.id],
                    speed = chip.speedOf(model),
                    npu = chip.usesNpu(model),
                    present = present,
                    badge = when {
                        model.id != top?.id -> null
                        goal == RankGoal.FASTEST -> R.string.model_fastest
                        goal == RankGoal.CAPABLE -> R.string.model_capable
                        else -> R.string.model_recommended
                    },
                    inUse = open && engineState is LlamaEngine.EngineState.Ready,
                    loading = open && engineState is LlamaEngine.EngineState.Loading,
                    fits = model.imported || device.canRun(model),
                    downloading = downloading,
                    waiting = !downloading && model.hfRepo in queued && !present,
                    deletable = present || (partial && !downloading),
                    onUse = {
                        if (manager.missingFiles(model).isNotEmpty()) manager.download(model)
                        app.taskGuard.run {
                            app.useModel(model)
                            onChosen()
                        }
                    },
                    onDownload = {
                        if (!app.engine.isInitialized()) manager.selectModel(model)
                        manager.download(model)
                    },
                    onCancel = { ModelDownloadService.cancelDownload(app, model.hfRepo) },
                    onDelete = { deleting = model },
                    modifier = Modifier.animateItem(),
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (speeds.memoryGbPerSecond > 0) {
                        Text(
                            stringResource(R.string.models_chip, device.socName, speeds.memoryGbPerSecond),
                            style = MaterialTheme.typography.bodySmall, color = TextTertiary,
                        )
                    }
                    Text(stringResource(R.string.scores_note), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                }
            }
            if (catalog.unsupported > 0) {
                item {
                    Text(
                        pluralStringResource(R.plurals.models_unsupported, catalog.unsupported, catalog.unsupported),
                        style = MaterialTheme.typography.bodySmall, color = TextTertiary,
                    )
                }
            }
        }
    }

    deleting?.let { model ->
        ConfirmDialog(
            stringResource(R.string.delete_model_confirm, model.name), stringResource(R.string.delete),
            onConfirm = { app.deleteModel(model).invokeOnCompletion { revision++ } },
            onDismiss = { deleting = null },
        )
    }
}

private const val SHORT_SCORES = 4

@Composable
private fun ModelRow(
    model: CatalogModel,
    facts: ModelFacts?,
    speed: Speed?,
    present: Boolean,
    npu: Boolean,
    badge: Int?,
    inUse: Boolean,
    loading: Boolean,
    fits: Boolean,
    downloading: Boolean,
    waiting: Boolean,
    deletable: Boolean,
    onUse: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    var expanded by rememberSaveable(model.id) { mutableStateOf(false) }
    val more = (facts?.scores?.size ?: 0) > SHORT_SCORES
    AppCard(modifier, selected = badge != null, onClick = if (more) ({ expanded = !expanded }) else null) {
        Column(Modifier.padding(16.dp).animateContentSize(Motion.standard()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (badge != null) Tag(stringResource(badge), Accent)
            Text(model.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            if (model.description.isNotEmpty()) {
                Text(model.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            val details = listOf(model.parameterCount, model.quantization, model.released.take(7), model.license)
            Text(
                (listOf(fileSize(model.totalBytes)) + details.filter { it.isNotEmpty() }).joinToString("  ·  "),
                style = MaterialTheme.typography.labelSmall, color = TextTertiary,
            )
            ModelStats(model, facts, speed.takeIf { fits }, npu = npu && fits, limit = if (expanded) Int.MAX_VALUE else SHORT_SCORES)
            if (!fits) {
                Text(
                    stringResource(R.string.model_too_big, fileSize(model.minRamMb * 1024L * 1024L)),
                    style = MaterialTheme.typography.bodySmall, color = Warning,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    inUse || loading -> Row(
                        Modifier.weight(1f).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val color = if (loading) Warning else Good
                        StatusDot(color)
                        Text(
                            stringResource(if (loading) R.string.model_loading else R.string.model_loaded),
                            style = MaterialTheme.typography.titleSmall, color = color,
                        )
                    }
                    present -> AppButton(stringResource(R.string.load_model), onUse, Modifier.weight(1f), primary = badge != null)
                    downloading || waiting -> AppButton(stringResource(if (waiting) R.string.cancel_waiting else R.string.cancel), onCancel, Modifier.weight(1f), primary = false)
                    else -> AppButton(
                        stringResource(R.string.model_download), onDownload, Modifier.weight(1f),
                        primary = badge != null, enabled = fits, icon = Icons.Default.Download,
                    )
                }
                if (deletable) IconTile(Icons.Default.Delete, stringResource(R.string.delete), onDelete)
            }
        }
    }
}
