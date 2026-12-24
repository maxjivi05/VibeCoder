package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import com.coding.assistant.media.MediaModel
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextTertiary

private enum class Shape(val label: Int, val width: Int, val height: Int) {
    SQUARE(R.string.media_square, 512, 512), WIDE(R.string.media_wide, 768, 432), TALL(R.string.media_tall, 432, 768)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateSheet(
    kinds: List<MediaKind>, suggestion: (MediaKind) -> MediaModel?, needsModel: (MediaKind) -> Boolean, onGetModel: (MediaKind) -> Unit,
    bytesLeft: (List<MediaModel>) -> Long, onCreate: (MediaRequest) -> Unit, onDownload: (MediaRequest, MediaModel) -> Unit, onDismiss: () -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(kinds.first()) }
    var prompt by rememberSaveable { mutableStateOf("") }
    var shape by rememberSaveable { mutableStateOf(Shape.SQUARE) }
    AppSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.media_create), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(kinds) { FilterChip(kind == it, { kind = it }, { Text(stringResource(nameOf(it))) }) }
            }
            OutlinedTextField(
                prompt, { prompt = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, shape = ControlShape,
                placeholder = { Text(stringResource(if (kind == MediaKind.SPEECH) R.string.media_say else R.string.media_describe), color = TextTertiary) },
            )
            if (kind == MediaKind.IMAGE) SegmentedControl(Shape.entries, shape, label = { stringResource(it.label) }, onSelect = { shape = it })
            val sized = kind == MediaKind.IMAGE
            val request = { MediaRequest(kind, prompt.trim(), pathFor(prompt, kind), if (sized) shape.width else 0, if (sized) shape.height else 0) }
            val model = suggestion(kind)
            if (model != null) {
                AppButton(
                    stringResource(R.string.media_download_create, model.name), { onDownload(request(), model); onDismiss() },
                    Modifier.fillMaxWidth(), enabled = prompt.isNotBlank(), icon = Icons.Default.Download,
                )
                Text(
                    "${fileSize(bytesLeft(listOf(model)))}  ·  ${model.license}", style = MaterialTheme.typography.bodySmall, color = TextTertiary,
                )
            } else if (needsModel(kind)) {
                AppButton(stringResource(R.string.media_get_model), { onDismiss(); onGetModel(kind) }, Modifier.fillMaxWidth(), icon = Icons.Default.Download)
            } else {
                AppButton(
                    stringResource(R.string.media_create),
                    { onCreate(request()); onDismiss() },
                    Modifier.fillMaxWidth(), enabled = prompt.isNotBlank(), icon = Icons.Default.AutoAwesome,
                )
            }
        }
    }
}

private fun pathFor(prompt: String, kind: MediaKind): String {
    val words = Regex("[a-z0-9]+").findAll(prompt.lowercase()).map { it.value }.take(5).joinToString("-").take(40)
    return "assets/${words.ifEmpty { kind.name.lowercase() }}-${System.currentTimeMillis() / 1000 % 100_000}.${kind.extension}"
}
