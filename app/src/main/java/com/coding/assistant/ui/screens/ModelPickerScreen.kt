package com.coding.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.coding.assistant.downloader.ModelRanking
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.DownloadProgress
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.TerminalAmber
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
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
                IconButton(onClick = { app.scope.launch { manager.scanForModels(force = true) } }) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.models_scan), tint = TextSecondary)
                }
            }
            IconButton(onClick = { importer.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.FileOpen, contentDescription = stringResource(R.string.model_import), tint = MatrixGreen)
            }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text(stringResource(R.string.models_search), color = TextTertiary) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(family == null, { family = null }, { Text(stringResource(R.string.models_all)) }) }
            items(catalog.models.map { it.family }.distinct()) { name ->
                FilterChip(family == name, { family = if (family == name) null else name }, { Text(name) })
            }
        }
        DownloadProgress(app, Modifier.padding(horizontal = 16.dp))
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            catalog.error?.let { item { MessageBanner(stringResource(R.string.models_scan_failed, it)) } }
            if (imported.isNotEmpty()) {
                item { Text(stringResource(R.string.models_imported), style = MaterialTheme.typography.labelSmall, color = TextTertiary) }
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
    Surface(color = NeuralSurface, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (recommended) {
                Text(stringResource(R.string.model_recommended), style = MaterialTheme.typography.labelSmall, color = MatrixGreen)
            }
            Text(model.name, style = MaterialTheme.typography.titleMedium, color = if (inUse) MatrixGreen else TextPrimary)
            if (model.description.isNotEmpty()) {
                Text(model.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            val details = listOf(model.parameterCount, model.quantization, model.released.take(7), model.license).filter { it.isNotEmpty() }
            Text(
                (details + fileSize(model.totalBytes)).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = TextTertiary,
            )
            if (!fits) {
                Text(
                    stringResource(R.string.model_too_big, fileSize(model.minRamMb * 1024L * 1024L)),
                    style = MaterialTheme.typography.bodySmall, color = TerminalAmber,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    inUse -> Text(
                        stringResource(R.string.model_in_use), style = MaterialTheme.typography.labelLarge,
                        color = MatrixGreen, modifier = Modifier.weight(1f),
                    )
                    present -> Button(onClick = onUse) { Text(stringResource(R.string.model_use)) }
                    else -> Button(onClick = onDownload, enabled = fits && !downloading) {
                        Text(stringResource(R.string.model_download, fileSize(model.totalBytes)))
                    }
                }
                if (present) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete, contentDescription = stringResource(R.string.delete),
                            tint = TextTertiary, modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
