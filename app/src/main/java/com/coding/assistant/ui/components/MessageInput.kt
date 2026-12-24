package com.coding.assistant.ui.components

import com.coding.assistant.ui.theme.Line
import com.coding.assistant.agent.MediaKind
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.Effort
import com.coding.assistant.ui.ChatViewModel
import com.coding.assistant.ui.ChatViewModel.Recording
import com.coding.assistant.ui.StagedAttachment
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.AppBackground
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.LineStrong
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.OnAccent
import com.coding.assistant.ui.theme.RaisedSurface
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun MessageInput(
    model: ChatViewModel,
    hint: String,
    busy: Boolean,
    effort: Effort,
    onEffort: (Effort) -> Unit,
    onTasks: () -> Unit,
    onCreate: (MediaKind) -> Unit,
    kinds: List<MediaKind>,
    onRecord: (Recording) -> Unit,
    onStop: () -> Unit,
    onSend: () -> Unit,
) {
    val recording = model.recording != Recording.NONE
    val canSend = !recording && model.pending.isEmpty() && (model.draft.isNotBlank() || model.attachments.isNotEmpty())
    var focused by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (focused) Accent.copy(alpha = 0.6f) else LineStrong, Motion.standard(), label = "edge")
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(InputShape).background(CardSurface)
            .border(1.dp, edge, InputShape),
    ) {
        AnimatedVisibility(visible = model.attachments.isNotEmpty() || model.pending.isNotEmpty()) { AttachmentRow(model) }
        Column {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.Bottom) {
                if (recording) {
                    FilledIconButton(
                        onClick = model::stopRecording,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Danger, contentColor = AppBackground),
                    ) { Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop_recording)) }
                } else {
                    AttachButton(model, kinds, onCreate, onRecord)
                }
                TextField(
                    value = model.draft,
                    onValueChange = { model.draft = it },
                    placeholder = {
                        Text(
                            when (model.recording) {
                                Recording.NONE -> hint
                                Recording.ATTACHMENT -> stringResource(R.string.recording)
                                Recording.DICTATION -> stringResource(R.string.listening)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (recording) Danger else TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    maxLines = 6,
                    modifier = Modifier.weight(1f).onFocusChanged { focused = it.isFocused },
                )
                if (!recording) {
                    IconButton(onClick = { onRecord(Recording.DICTATION) }, enabled = model.pending.isEmpty()) {
                        Icon(Icons.Default.Mic, contentDescription = stringResource(R.string.voice_input), tint = TextSecondary)
                    }
                }
                val stops = busy && !canSend
                FilledIconButton(
                    onClick = if (stops) onStop else onSend,
                    enabled = stops || canSend,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (stops) Danger else Accent,
                        contentColor = OnAccent,
                        disabledContainerColor = RaisedSurface,
                    ),
                ) {
                    AnimatedContent(
                        stops, label = "send",
                        transitionSpec = { (scaleIn(Motion.settle(), 0.6f) + fadeIn()) togetherWith (scaleOut(Motion.quick(), 0.6f) + fadeOut()) },
                    ) { stop ->
                        if (stop) Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop))
                        else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
                    }
                }
            }
            Row(Modifier.padding(start = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EffortChip(effort, onEffort)
                TaskChip(onTasks)
            }
        }
    }
}

private val InputShape = RoundedCornerShape(26.dp)

@Composable
private fun AttachButton(model: ChatViewModel, kinds: List<MediaKind>, onCreate: (MediaKind) -> Unit, onRecord: (Recording) -> Unit) {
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
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.attach), tint = TextSecondary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Entry(R.string.attach_photo, Icons.Default.Image) {
                photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            Entry(R.string.attach_file, Icons.AutoMirrored.Filled.InsertDriveFile) { file.launch("*/*") }
            Entry(R.string.attach_audio, Icons.Default.AudioFile) { file.launch("audio/*") }
            Entry(R.string.attach_record, Icons.Default.Mic) { onRecord(Recording.ATTACHMENT) }
            if (kinds.isNotEmpty()) {
                HorizontalDivider(color = Line)
                Entry(R.string.media_create, Icons.Default.AutoAwesome) { onCreate(kinds.first()) }
            }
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
            Chip(item.name, R.string.remove_attachment, { if (model.attachments.remove(item)) item.discard() }, Modifier.animateItem()) {
                when (item.kind) {
                    StagedAttachment.Kind.IMAGE ->
                        MediaImage(item.path, 128, ContentScale.Crop, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
                    StagedAttachment.Kind.VIDEO -> Icon(Icons.Default.Movie, null, tint = Accent, modifier = Modifier.size(24.dp))
                    StagedAttachment.Kind.AUDIO -> Icon(Icons.Default.AudioFile, null, tint = Accent, modifier = Modifier.size(24.dp))
                    StagedAttachment.Kind.FILE ->
                        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = Accent, modifier = Modifier.size(24.dp))
                }
            }
        }
        items(model.pending) { work ->
            val stage = stringResource(work.stage)
            val label = work.fraction?.let { stringResource(R.string.download_progress, stage, (it * 100).toInt()) } ?: stage
            Chip(label, R.string.cancel, { work.job?.cancel() }, Modifier.animateItem()) {
                CircularProgressIndicator(Modifier.padding(4.dp).size(16.dp), color = Accent, strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun Chip(label: String, action: Int, onAction: () -> Unit, modifier: Modifier, icon: @Composable () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(8.dp)).background(RaisedSurface).padding(start = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon()
        Text(
            label.let { if (it.length > 32) it.take(30) + "…" else it },
            style = MaterialTheme.typography.labelSmall, color = TextSecondary,
        )
        IconButton(onClick = onAction) {
            Icon(Icons.Default.Close, contentDescription = stringResource(action), tint = TextTertiary, modifier = Modifier.size(16.dp))
        }
    }
}
