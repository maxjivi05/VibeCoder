package com.coding.assistant.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.downloader.RankGoal
import com.coding.assistant.media.MediaModel
import com.coding.assistant.media.Processor
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning

@Composable
fun MediaModels(app: MainApplication, kinds: List<MediaKind>, goal: RankGoal) {
    val media = app.media
    val choices by media.choices.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val queued by ModelDownloadService.queued.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<MediaModel?>(null) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        kinds.forEach { kind ->
            val models = media.sorted(kind, goal)
            val top = models.firstOrNull(media::fits)
            if (kinds.size > 1) item(key = kind) { SectionLabel(stringResource(nameOf(kind)), Modifier.padding(top = 6.dp)) }
            items(models, key = { it.id }) { model ->
                val present = remember(model, download, revision) { media.installed(model) }
                val started = remember(model, download, revision) { media.started(model) }
                val active = remember(model, download, revision, choices) { media.choose(kind) == model }
                val running = download.active && download.group == model.id
                MediaModelRow(
                    model, badge = when {
                        model != top -> null
                        goal == RankGoal.FASTEST -> R.string.model_fastest
                        goal == RankGoal.CAPABLE -> R.string.model_capable
                        else -> R.string.model_recommended
                    },
                    seconds = choices.seconds[model.id], processor = choices.processors[model.id], npuProblem = choices.npuProblems[model.id], fits = media.fits(model), present = present, active = active,
                    loading = !present && (running || model.id in queued), deletable = present || started && !running,
                    onDownload = { media.download(model) }, onCancel = { media.cancelDownload(model) }, onUse = { media.prefer(kind, model) },
                    onDelete = { deleting = model }, modifier = Modifier.animateItem(),
                )
            }
        }
    }
    deleting?.let { model ->
        ConfirmDialog(
            stringResource(R.string.delete_model_confirm, model.name), stringResource(R.string.delete),
            onConfirm = {
                media.delete(model, app.modelManager.catalog.value.models.map { it.fileName }.toSet())
                revision++
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun MediaModelRow(
    model: MediaModel, badge: Int?, seconds: Double?, processor: Processor?, npuProblem: String?, fits: Boolean, present: Boolean, active: Boolean, loading: Boolean, deletable: Boolean,
    onDownload: () -> Unit, onCancel: () -> Unit, onUse: () -> Unit, onDelete: () -> Unit, modifier: Modifier,
) {
    val links = LocalUriHandler.current
    AppCard(modifier, selected = badge != null) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (badge != null) Tag(stringResource(badge), Accent)
            Text(model.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Text(model.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${fileSize(model.totalBytes)}  ·  ", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                Text(
                    model.license, style = MaterialTheme.typography.labelSmall, color = Accent,
                    modifier = Modifier.clickable { runCatching { links.openUri(model.licenseUrl) } }.padding(vertical = 6.dp),
                )
            }
            if (seconds != null) {
                Text(
                    listOfNotNull(stringResource(R.string.media_last_time, DateUtils.formatElapsedTime(seconds.toLong())), processor).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                )
            }
            if (npuProblem != null) {
                Text("${stringResource(R.string.npu_failed)}\n$npuProblem", style = MaterialTheme.typography.bodySmall, color = Warning)
            }
            if (!fits) {
                Text(
                    stringResource(R.string.model_too_big, fileSize(model.minRamMb * 1024L * 1024L)),
                    style = MaterialTheme.typography.bodySmall, color = Warning,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    present && active -> Row(
                        Modifier.weight(1f).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(Good)
                        Text(stringResource(R.string.model_in_use), style = MaterialTheme.typography.titleSmall, color = Good)
                    }
                    loading -> AppButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f), primary = false)
                    present -> AppButton(stringResource(R.string.model_use), onUse, Modifier.weight(1f), primary = false, enabled = fits)
                    else -> AppButton(
                        stringResource(R.string.model_download), onDownload, Modifier.weight(1f), primary = badge != null, enabled = fits,
                        icon = Icons.Default.Download,
                    )
                }
                if (deletable) IconTile(Icons.Default.Delete, stringResource(R.string.delete), onDelete)
            }
        }
    }
}
