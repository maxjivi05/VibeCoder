package com.coding.assistant.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.GitHubTokenDialog
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionCard
import com.coding.assistant.ui.components.TextPrompt
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.TerminalAmber
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.workspace.FileEntry
import com.coding.assistant.workspace.FileIndexer
import com.coding.assistant.workspace.SavedWorkspace
import com.coding.assistant.workspace.StoragePaths
import com.coding.assistant.workspace.WorkspaceProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun WorkspaceScreen(app: MainApplication, onOpened: () -> Unit) {
    val manager = app.workspaceManager
    val state by manager.state.collectAsStateWithLifecycle()
    val project = state.activeProject

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(project?.rootPath?.substringAfterLast('/') ?: stringResource(R.string.tab_workspace)) {
            if (project != null) {
                IconButton(onClick = { app.scope.launch { manager.refresh() } }) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh), tint = TextSecondary)
                }
                IconButton(onClick = manager::clearWorkspace) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close_project), tint = TextSecondary)
                }
            }
        }
        AnimatedVisibility(visible = state.isIndexing) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.progress.ifBlank { stringResource(R.string.indexing) }, style = MaterialTheme.typography.labelSmall, color = TextTertiary)
            }
        }
        state.lastError?.let { MessageBanner(it, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        AnimatedContent(project?.rootPath, label = "project") { root ->
            if (root != null && project != null) ProjectView(app, project) else ProjectList(app, state.isIndexing, onOpened)
        }
    }
}

@Composable
private fun ProjectList(app: MainApplication, busy: Boolean, onOpened: () -> Unit) {
    val manager = app.workspaceManager
    val state by manager.state.collectAsStateWithLifecycle()
    val hasToken by app.gitCredentialManager.hasToken.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var baseDir by remember { mutableStateOf(manager.getBaseDir().path) }
    var revision by remember { mutableStateOf(0) }
    val projects by produceState(emptyList<SavedWorkspace>(), baseDir, revision, state) {
        value = withContext(Dispatchers.IO) {
            (manager.getSavedWorkspaces().filter { it.rootUri.isNotBlank() || File(it.rootPath).isDirectory } + manager.listRepos())
                .distinctBy { it.rootPath }
        }
    }
    var cloneInput by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SavedWorkspace?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingToken by remember { mutableStateOf(false) }
    val unusable = stringResource(R.string.folder_unusable)

    fun open(action: suspend () -> Result<*>) {
        error = null
        app.scope.launch { if (action().isSuccess) withContext(Dispatchers.Main) { onOpened() } }
    }

    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) open { manager.openDocumentTree(uri) }
    }
    val base = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val path = StoragePaths.fromTreeUri(uri)
            val result = path?.let(manager::setBaseDir)
            error = if (result == null) unusable else result.exceptionOrNull()?.message
            baseDir = manager.getBaseDir().path
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { folder.launch(null) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.open_folder)) }
                OutlinedButton(onClick = { creating = true }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.new_project)) }
            }
        }
        error?.let { item { MessageBanner(it, onDismiss = { error = null }) } }
        item {
            SectionCard(stringResource(R.string.clone_repository), Icons.Default.Code) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cloneInput, onValueChange = { cloneInput = it }, singleLine = true, modifier = Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.clone_hint), color = TextTertiary) },
                    )
                    Button(
                        onClick = {
                            val url = cloneInput
                            open { manager.cloneRepository(url).onSuccess { cloneInput = "" } }
                        },
                        enabled = cloneInput.isNotBlank() && !busy,
                    ) { Text(stringResource(R.string.clone)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.github_token) + ": " +
                            stringResource(if (hasToken) R.string.connected else R.string.not_connected),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasToken) MatrixGreen else TextTertiary, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { editingToken = true }) { Text(stringResource(R.string.change)) }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.projects_folder), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                    Text(
                        baseDir, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { base.launch(null) }) { Text(stringResource(R.string.change)) }
            }
        }
        if (projects.isNotEmpty()) {
            item { Text(stringResource(R.string.projects), style = MaterialTheme.typography.titleMedium, color = TextPrimary) }
        }
        items(projects, key = { it.rootPath }) { saved ->
            ProjectRow(
                saved, enabled = !busy, onOpen = { open { manager.reopen(saved) } },
                onDelete = if (File(saved.rootPath).parent == baseDir) ({ deleting = saved }) else null,
                modifier = Modifier.animateItem(),
            )
        }
    }

    if (editingToken) GitHubTokenDialog(app) { editingToken = false }
    if (creating) {
        TextPrompt(
            title = stringResource(R.string.new_project), initial = "", confirm = stringResource(R.string.create),
            label = stringResource(R.string.project_name),
            onConfirm = { name -> open { manager.createProject(name).onFailure { error = it.message } } },
            onDismiss = { creating = false },
        )
    }
    deleting?.let { target ->
        ConfirmDialog(
            stringResource(R.string.delete_project_confirm, target.name), stringResource(R.string.delete),
            onConfirm = {
                scope.launch {
                    manager.deleteRepo(File(target.rootPath)).onFailure { error = it.message }
                    revision++
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun ProjectRow(saved: SavedWorkspace, enabled: Boolean, onOpen: () -> Unit, onDelete: (() -> Unit)?, modifier: Modifier) {
    Surface(onClick = onOpen, enabled = enabled, color = NeuralSurface, shape = RoundedCornerShape(8.dp), modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val git = saved.gitRemote.isNotBlank()
            Icon(
                if (git) Icons.Default.Code else Icons.Default.Folder, contentDescription = null,
                tint = if (git) TerminalAmber else TextTertiary, modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(saved.name, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    saved.gitRemote.ifBlank { saved.rootPath }, style = MaterialTheme.typography.labelSmall, color = TextTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete, contentDescription = stringResource(R.string.delete_project),
                        tint = TextTertiary, modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectView(app: MainApplication, project: WorkspaceProject) {
    val expanded = remember(project.rootPath) { mutableStateMapOf<String, Unit>() }
    val children = remember(project) {
        project.files.groupBy { it.path.substringBeforeLast('/') }
            .mapValues { (_, list) -> list.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) }
    }
    val visible = ArrayList<Pair<FileEntry, Int>>()
    fun collect(parent: String, depth: Int) {
        children[parent].orEmpty().forEach { entry ->
            visible += entry to depth
            if (entry.isDirectory && entry.path in expanded) collect(entry.path, depth + 1)
        }
    }
    collect(project.rootPath, 0)
    var viewing by remember { mutableStateOf<FileEntry?>(null) }

    Column(Modifier.fillMaxSize()) {
        val languages = project.languageBreakdown.entries.sortedByDescending { it.value }.take(3)
            .joinToString(", ") { FileIndexer.languageName(it.key) }
        val summary = listOf(
            pluralStringResource(R.plurals.file_count, project.fileCount, project.fileCount), fileSize(project.totalSizeBytes), languages,
        ).filter { it.isNotBlank() }.joinToString(" · ")
        Text(summary, style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(visible, key = { it.first.path }) { (entry, depth) ->
                val open = entry.path in expanded
                FileRow(entry, depth, open, Modifier.animateItem()) {
                    when {
                        !entry.isDirectory -> viewing = entry
                        open -> expanded.remove(entry.path)
                        else -> expanded[entry.path] = Unit
                    }
                }
            }
        }
    }
    viewing?.let { FileSheet(app, it) { viewing = null } }
}

@Composable
private fun FileRow(entry: FileEntry, depth: Int, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 40.dp)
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
            contentDescription = null, tint = if (entry.isDirectory) TerminalAmber else TextTertiary, modifier = Modifier.size(18.dp),
        )
        Text(
            entry.name, style = MaterialTheme.typography.bodySmall, color = TextPrimary, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (!entry.isDirectory) Text(fileSize(entry.sizeBytes), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileSheet(app: MainApplication, entry: FileEntry, onDismiss: () -> Unit) {
    val note = stringResource(R.string.file_truncated)
    val text by produceState("", entry.path) {
        value = withContext(Dispatchers.IO) {
            app.agent.workspace.files.readTextLimited(entry.path, MAX_VIEW_BYTES).fold(
                { if (it.truncated) "${it.text}\n\n$note" else it.text },
                { it.message.orEmpty() },
            )
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = NeuralSurfaceVariant) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            SelectionContainer(Modifier.padding(vertical = 8.dp).verticalScroll(rememberScrollState())) {
                Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = TextPrimary)
            }
        }
    }
}

private const val MAX_VIEW_BYTES = 60_000
