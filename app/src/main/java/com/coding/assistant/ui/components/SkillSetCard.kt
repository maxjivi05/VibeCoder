package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.skills.SkillSets
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary

@Composable
fun SkillSetCard(
    entry: SkillSets.Entry, sets: SkillSets, modifier: Modifier = Modifier, title: String = entry.set.name,
    onSkip: (() -> Unit)? = null, onDelete: (() -> Unit)? = null,
) {
    AppCard(modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(entry.set.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                if (onDelete != null && entry.installed != null && entry.progress == null) IconTile(Icons.Default.Delete, stringResource(R.string.delete), onDelete)
            }
            entry.error?.let { MessageBanner(stringResource(R.string.skill_set_failed, it), onDismiss = { sets.dismissError(entry.set.id) }) }
            val progress = entry.progress
            if (progress != null) {
                Progress(stringResource(R.string.download_progress, entry.set.name, (progress * 100).toInt()), progress, onCancel = { sets.cancel(entry.set.id) })
            } else if (entry.canDownload) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(
                        stringResource(if (entry.hasUpdate) R.string.skill_set_update else R.string.media_download_size, fileSize(entry.set.bytes)),
                        { sets.install(entry.set.id) }, Modifier.weight(1f), icon = Icons.Default.Download,
                    )
                    if (onSkip != null) TextButton(onClick = onSkip) { Text(stringResource(R.string.skill_set_skip)) }
                }
            }
        }
    }
}
