package com.coding.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.downloader.DownloadState
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.TextSecondary

@Composable
fun DownloadProgress(app: MainApplication, modifier: Modifier = Modifier) {
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val importing by app.modelManager.importState.collectAsStateWithLifecycle()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimatedVisibility(visible = download.active) {
            Progress(
                label = if (download.phase == DownloadState.Phase.VERIFYING) stringResource(R.string.download_verifying)
                else stringResource(R.string.download_progress, download.fileName, (download.progress * 100).toInt()),
                fraction = download.progress.takeIf { download.total > 0 && download.phase == DownloadState.Phase.DOWNLOADING },
                onCancel = { ModelDownloadService.cancelDownload(app) },
            )
        }
        AnimatedVisibility(visible = importing.isImporting) {
            Progress(stringResource(R.string.import_running, importing.fileName), importing.progress.takeIf { it > 0f }, null)
        }
        download.error?.let { MessageBanner(it, onDismiss = ModelDownloadService::dismissError) }
        importing.error?.let { MessageBanner(it, onDismiss = app.modelManager::dismissImportError) }
    }
}

@Composable
private fun Progress(label: String, fraction: Float?, onCancel: (() -> Unit)?) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label, style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (onCancel != null) TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
        if (fraction == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp), trackColor = Line)
        } else {
            val shown by animateFloatAsState(fraction, label = "progress")
            LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth().height(4.dp), trackColor = Line, gapSize = 0.dp, drawStopIndicator = {})
        }
    }
}
