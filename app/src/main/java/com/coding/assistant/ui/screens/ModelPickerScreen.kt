package com.coding.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.downloader.CatalogModel
import com.coding.assistant.downloader.DeviceCompatChecker
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.downloader.ModelRanking
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.DownloadProgress
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionLabel
import com.coding.assistant.ui.components.StatusDot
import com.coding.assistant.ui.components.Tag
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning
import kotlinx.coroutines.launch

@Composable
fun ModelPickerScreen(app: MainApplication, onBack: () -> Unit) {
    val manager = app.modelManager
    val selected by manager.selectedModel.collectAsStateWithLifecycle()
    val imported by manager.imported.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val device = remember { DeviceCompatChecker(app).getCapabilities() }
    var query by rememberSaveable { mutableStateOf("") }
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<CatalogModel?>(null) }
    var revision by remember { mutableIntStateOf(0) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.scope.launch { manager.importModel(uri) }
    }

    val catalog by manager.catalog.collectAsStateWithLifecycle()
    val scanning by manager.scanning.collectAsStateWithLifecycle()
    val best = remember(catalog) { manager.recommended() }
    LaunchedEffect(Unit) { manager.scanForModels(force = false) }

    val models = remember(query, family, catalog) {
        ModelRanking.sorted(catalog.models, device.totalRamMb).filter {
            (family == null || it.family == family) &&
                (query.isBlank() || it.name.contains(query.trim(), true) || it.description.contains(query.trim(), true))
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.models_title), onBack) {
            if (scanning) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                IconTile(Icons.Default.Refresh, stringResource(R.string.models_scan), { app.scope.launch { manager.scanForModels(force = true) } })
            }
            IconTile(Icons.Default.FileOpen, stringResource(R.string.model_import), { importer.launch(arrayOf("*/*")) })
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextTertiary) },
            placeholder = { Text(stringResource(R.string.models_search), color = TextTertiary) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(family == null, { family = null }, { Text(stringResource(R.string.models_all)) }) }
            items(catalog.models.map { it.family }.distinct()) { name ->
                FilterChip(family == name, { family = if (family == name) null else name }, { Text(name) })
            }
        }
        DownloadProgress(app, Modifier.padding(horizontal = 16.dp))
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            catalog.error?.let { item { MessageBanner(stringResource(R.string.models_scan_failed, it)) } }
            if (imported.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.models_imported)) }
            }
            items(imported + models, key = { it.id }) { model ->
                val present = remember(model, download, revision, imported) { manager.isModelDownloaded(model.fileName) }
                ModelRow(
                    model = model,
                    present = present,
                    recommended = model.id == best.id,
                    inUse = selected.id == model.id && present,
                    fits = model.imported || device.canRun(model),
                    downloading = download.active && download.fileName in listOf(model.fileName, model.mmprojFile),
                    onUse = {
                        if (manager.missingFiles(model).isNotEmpty()) manager.download(model)
                        app.useModel(model)
                    },
                    onDownload = {
                        manager.selectModel(model)
                        manager.download(model)
                    },
                    onDelete = { deleting = model },
                    modifier = Modifier.animateItem(),
                )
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

@Composable
private fun ModelRow(
    model: CatalogModel,
    present: Boolean,
    recommended: Boolean,
    inUse: Boolean,
    fits: Boolean,
    downloading: Boolean,
    onUse: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    AppCard(modifier, selected = recommended) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (recommended) Tag(stringResource(R.string.model_recommended), Accent)
            Text(model.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            if (model.description.isNotEmpty()) {
                Text(model.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            val details = listOf(model.parameterCount, model.quantization, model.released.take(7), model.license)
            Text(
                (listOf(fileSize(model.totalBytes)) + details.filter { it.isNotEmpty() }).joinToString("  ·  "),
                style = MaterialTheme.typography.labelSmall, color = TextTertiary,
            )
            if (!fits) {
                Text(
                    stringResource(R.string.model_too_big, fileSize(model.minRamMb * 1024L * 1024L)),
                    style = MaterialTheme.typography.bodySmall, color = Warning,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    inUse -> Row(
                        Modifier.weight(1f).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(Good)
                        Text(stringResource(R.string.model_in_use), style = MaterialTheme.typography.titleSmall, color = Good)
                    }
                    present -> AppButton(stringResource(R.string.model_use), onUse, Modifier.weight(1f), primary = recommended)
                    else -> AppButton(
                        stringResource(R.string.model_download), onDownload, Modifier.weight(1f),
                        primary = recommended, enabled = fits && !downloading, icon = Icons.Default.Download,
                    )
                }
                if (present) IconTile(Icons.Default.Delete, stringResource(R.string.delete), onDelete)
            }
        }
    }
}
