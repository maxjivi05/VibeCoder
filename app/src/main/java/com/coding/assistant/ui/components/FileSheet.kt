package com.coding.assistant.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.coding.assistant.R
import com.coding.assistant.agent.WorkspaceFiles
import com.coding.assistant.ui.AttachmentImporter
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CodeStyle
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.workspace.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun FileRow(entry: FileEntry, depth: Int, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 44.dp)
            .padding(start = (16 + depth.coerceAtMost(8) * 14).dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            when {
                !entry.isDirectory -> Icons.AutoMirrored.Filled.InsertDriveFile
                open -> Icons.Default.FolderOpen
                else -> Icons.Default.Folder
            },
            contentDescription = null, tint = if (entry.isDirectory) Accent else TextTertiary, modifier = Modifier.size(18.dp),
        )
        Text(
            entry.name, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (!entry.isDirectory) Text(fileSize(entry.sizeBytes), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSheet(files: WorkspaceFiles, start: String, startInFolder: Boolean = false, onDismiss: () -> Unit) {
    var path by remember { mutableStateOf(if (startInFolder) parentOf(start) else start) }
    var isFolder by remember { mutableStateOf(startInFolder) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val noApp = stringResource(R.string.open_with_none)
    val showFolder = { folder: String -> path = folder; isFolder = true; error = null }

    AppSheet(onDismiss) {
        BackHandler(enabled = !isFolder && startInFolder) { showFolder(parentOf(path)) }
        Column(Modifier.fillMaxWidth().animateContentSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    val root = files.rootDir?.name ?: path
                    Text(
                        path.trimEnd('/').substringAfterLast('/').ifEmpty { root }, style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val parent = parentOf(path)
                    if (parent.isNotEmpty()) {
                        Text(parent, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (isFolder) {
                    if (!files.isRoot(path)) IconTile(Icons.Default.ArrowUpward, stringResource(R.string.folder_up), { showFolder(parentOf(path)) })
                } else {
                    IconTile(Icons.Default.Folder, stringResource(R.string.show_folder), { showFolder(parentOf(path)) })
                    IconTile(
                        Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.open_with),
                        { scope.launch { if (!openOutside(context, files, path)) error = noApp } },
                    )
                }
            }
            error?.let { MessageBanner(it, onDismiss = { error = null }) }
            key(path, isFolder) {
                if (isFolder) {
                    FolderContent(files, path) { entry ->
                        if (entry.isDirectory) showFolder(entry.path) else { path = entry.path; isFolder = false }
                    }
                } else FileContent(files, path)
            }
        }
    }
}

private fun parentOf(path: String): String = path.trimEnd('/').let { if ('/' in it) it.substringBeforeLast('/').ifEmpty { "/" } else "" }

@Composable
private fun FolderContent(files: WorkspaceFiles, path: String, onOpen: (FileEntry) -> Unit) {
    val listed by produceState<Result<List<FileEntry>>?>(null, path) { value = withContext(Dispatchers.IO) { files.list(path) } }
    val result = listed ?: return
    val entries = result.getOrDefault(emptyList())
    if (entries.isEmpty()) {
        Text(
            result.exceptionOrNull()?.message ?: stringResource(R.string.folder_empty), style = MaterialTheme.typography.bodyMedium,
            color = TextTertiary, modifier = Modifier.padding(vertical = 16.dp),
        )
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        items(entries, key = { it.path }) { FileRow(it, 0, false, Modifier) { onOpen(it) } }
    }
}

@Composable
private fun FileContent(files: WorkspaceFiles, path: String) {
    val image = remember(path) { files.fileFor(path)?.path?.takeIf { AttachmentImporter.isImage(it) } }
    if (image != null) {
        MediaImage(image, IMAGE_SIDE, ContentScale.Fit, Modifier.fillMaxWidth().padding(bottom = 24.dp))
        return
    }
    val clip = remember(path) { files.fileFor(path)?.takeIf { it.isFile && ClipTypes.isClip(it.name) } }
    if (clip != null) {
        ClipCard(clip, Modifier.padding(bottom = 24.dp))
        return
    }
    val note = stringResource(R.string.file_truncated)
    val text by produceState("", path) {
        value = withContext(Dispatchers.IO) {
            files.readTextLimited(path, MAX_VIEW_BYTES).fold(
                { if (it.truncated) "${it.text}\n\n$note" else it.text },
                { it.message.orEmpty() },
            )
        }
    }
    SelectionContainer(Modifier.padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
        Text(text, style = CodeStyle, color = TextPrimary)
    }
}

private suspend fun openOutside(context: Context, files: WorkspaceFiles, path: String): Boolean {
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            files.documentUri(path) ?: files.fileFor(path)?.let { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
        }.getOrNull()
    } ?: return false
    val extension = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    val known = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "text/plain"
    val isText = known.startsWith("video/") &&
        withContext(Dispatchers.IO) { runCatching { AttachmentImporter.isText(files.readBytes(path, AttachmentImporter.PROBE_BYTES).first) }.getOrDefault(false) }
    val type = if (isText) "text/plain" else known
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (view.resolveActivity(context.packageManager) == null) return false
    return try {
        context.startActivity(Intent.createChooser(view, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

private const val MAX_VIEW_BYTES = 60_000
private const val IMAGE_SIDE = 1600
