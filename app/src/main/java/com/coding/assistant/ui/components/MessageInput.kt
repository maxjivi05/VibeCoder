package com.coding.assistant.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.ui.ChatViewModel
import com.coding.assistant.ui.StagedAttachment
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralBackground
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun MessageInput(
    model: ChatViewModel,
    hint: String,
    enabled: Boolean,
    busy: Boolean,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onSent: () -> Unit,
) {
    val canSend = enabled && !model.recording && (model.draft.isNotBlank() || model.attachments.isNotEmpty())
    Surface(color = NeuralSurface) {
        Column {
            AnimatedVisibility(visible = model.attachments.isNotEmpty()) { AttachmentRow(model) }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                if (model.recording) {
                    FilledIconButton(
                        onClick = model::stopRecording,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = PulsingRed, contentColor = NeuralBackground),
                    ) { Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop_recording)) }
                } else {
                    AttachButton(model, onRecord)
                }
                OutlinedTextField(
                    value = model.draft,
                    onValueChange = { model.draft = it },
                    placeholder = {
                        Text(
                            if (model.recording) stringResource(R.string.recording) else hint,
                            color = if (model.recording) PulsingRed else TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = RoundedCornerShape(12.dp),
                    maxLines = 6,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                val stops = busy && !canSend
                FilledIconButton(
                    onClick = {
                        if (stops) onStop() else {
                            model.send()
                            onSent()
                        }
                    },
                    enabled = stops || canSend,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (stops) PulsingRed else MatrixGreen,
                        contentColor = NeuralBackground,
                        disabledContainerColor = NeuralSurfaceVariant,
                    ),
                ) {
                    AnimatedContent(stops, label = "send") { stop ->
                        if (stop) Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop))
                        else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachButton(model: ChatViewModel, onRecord: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(model::import) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(model::import) }

    @Composable
    fun Entry(label: Int, icon: ImageVector, action: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = { open = false; action() },
    )

    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.attach), tint = MatrixGreen)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Entry(R.string.attach_photo, Icons.Default.Image) {
                photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            Entry(R.string.attach_file, Icons.AutoMirrored.Filled.InsertDriveFile) { file.launch("*/*") }
            Entry(R.string.attach_audio, Icons.Default.AudioFile) { file.launch("audio/*") }
            Entry(R.string.attach_record, Icons.Default.Mic, onRecord)
        }
    }
}

@Composable
private fun AttachmentRow(model: ChatViewModel) {
    LazyRow(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(model.attachments, key = { it.path }) { item ->
            Row(
                Modifier.animateItem().clip(RoundedCornerShape(8.dp)).background(NeuralSurfaceVariant).padding(start = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (item.kind) {
                    StagedAttachment.Kind.IMAGE ->
                        MediaImage(item.path, 128, ContentScale.Crop, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
                    StagedAttachment.Kind.AUDIO -> Icon(Icons.Default.AudioFile, null, tint = MatrixGreen, modifier = Modifier.size(24.dp))
                    StagedAttachment.Kind.FILE ->
                        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = MatrixGreen, modifier = Modifier.size(24.dp))
                }
                Text(
                    item.name.let { if (it.length > 20) it.take(18) + "…" else it },
                    style = MaterialTheme.typography.labelSmall, color = TextSecondary,
                )
                IconButton(onClick = { model.attachments.remove(item) }) {
                    Icon(
                        Icons.Default.Close, contentDescription = stringResource(R.string.remove_attachment),
                        tint = TextTertiary, modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
