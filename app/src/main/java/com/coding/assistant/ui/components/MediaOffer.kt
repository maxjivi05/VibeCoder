package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary

@Composable
fun MediaOffer(app: MainApplication, open: List<TaskStep>, onOtherModels: (MediaKind) -> Unit, modifier: Modifier = Modifier) {
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val queued by ModelDownloadService.queued.collectAsStateWithLifecycle()
    val choices by app.media.choices.collectAsStateWithLifecycle()
    val blocked = remember(open, download.fileName, download.active, choices) { open.filter { step -> step.media?.let { app.media.choose(it) } == null } }
    val (possible, impossible) = blocked.mapNotNull { it.media }.partition { app.media.recommended(it) != null }
        .let { (yes, no) -> yes.map { it.kind }.distinct() to no.map { it.kind }.distinct() }
    val models = blocked.mapNotNull { it.media }.mapNotNull { app.media.recommended(it) }.distinct()
    val coming = models.isNotEmpty() && models.any { it.id == download.group && download.active || it.id in queued }
    AppCard(modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val names = models.joinToString { it.name }
            val waiting = blocked.filter { it.media?.kind in possible }
            val title = when {
                waiting.size == 1 -> stringResource(R.string.media_download_one, names, waiting.single().media?.path.orEmpty().substringAfterLast('/'))
                waiting.isNotEmpty() -> pluralStringResource(R.plurals.media_download_many, waiting.size, waiting.size, names)
                impossible.isEmpty() || open.size > blocked.size -> (open.size - blocked.size).let { pluralStringResource(R.plurals.media_ready, it, it) }
                else -> null
            }
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
            if (impossible.isNotEmpty()) {
                Text(
                    stringResource(R.string.media_too_little_memory, impossible.map { stringResource(nameOf(it)) }.joinToString()),
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                )
            }
            if (coming || download.error != null) DownloadProgress(app)
            if (!coming && title != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (models.isNotEmpty()) {
                        AppButton(
                            stringResource(R.string.media_download_size, fileSize(app.media.bytesLeft(models))),
                            { app.agent.waitForModels(); models.forEach(app.media::download) }, Modifier.weight(1f), icon = Icons.Default.Download,
                        )
                        TextButton(onClick = { app.agent.waitForModels(); onOtherModels(possible.first()) }) { Text(stringResource(R.string.media_other_models)) }
                    } else {
                        val finish = stringResource(R.string.media_finish)
                        AppButton(stringResource(R.string.media_create), { app.agent.finishMedia(finish) }, Modifier.weight(1f), icon = Icons.Default.AutoAwesome)
                    }
                }
            }
        }
    }
}
