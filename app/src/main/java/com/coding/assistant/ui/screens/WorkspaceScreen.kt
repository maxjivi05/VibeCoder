package com.coding.assistant.ui.screens

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.coding.assistant.MainApplication
import com.coding.assistant.ui.theme.*
import com.coding.assistant.workspace.FileEntry
import com.coding.assistant.workspace.WorkspaceProject
import kotlinx.coroutines.launch
import java.io.File

/** Best-effort conversion of a SAF tree URI to a real filesystem path git can use. */
private fun treeUriToFilePath(uri: Uri): String? {
    return try {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val parts = docId.split(":", limit = 2)
        val volume = parts[0]
        val rel = parts.getOrElse(1) { "" }
        val base = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume" // removable SD / USB volume
        }
        (if (rel.isBlank()) base else "$base/$rel").trimEnd('/')
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MainApplication
    val workspaceManager = app.workspaceManager
    val scope = rememberCoroutineScope()
    val workspaceState by workspaceManager.state.collectAsState()

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                workspaceManager.addDocumentTree(uri)
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        // Individual files — handled by the agent
    }

    // Working directory (base folder for all repos)
    var baseDir by remember { mutableStateOf(workspaceManager.getBaseDir().absolutePath) }
    var repos by remember { mutableStateOf(workspaceManager.listRepos()) }
    var workdirError by remember { mutableStateOf<String?>(null) }
    var repoToDelete by remember { mutableStateOf<com.coding.assistant.workspace.SavedWorkspace?>(null) }

    // Keep the repo list fresh as the active project changes (clone/open/close).
    LaunchedEffect(workspaceState.activeProject) {
        repos = workspaceManager.listRepos()
    }

    val workdirPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            val path = treeUriToFilePath(uri)
            if (path == null) {
                workdirError = "Couldn't resolve that folder to a usable path. Try a folder on internal storage."
            } else {
                val res = workspaceManager.setBaseDir(path)
                if (res.isSuccess) {
                    baseDir = res.getOrThrow().absolutePath
                    repos = workspaceManager.listRepos()
                    workdirError = null
                } else {
                    workdirError = res.exceptionOrNull()?.message ?: "Invalid folder"
                }
            }
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = MatrixGreen,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Workspace",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = NeuralBackground,
                ),
                actions = {
                    if (workspaceState.activeProject != null) {
                        IconButton(onClick = { workspaceManager.clearWorkspace() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close workspace",
                                tint = TextSecondary,
                            )
                        }
                    }
                },
            )
            HorizontalDivider(color = GridLine, thickness = 0.5.dp)
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val project = workspaceState.activeProject

            if (project == null) {
                var showGitTokenDialog by remember { mutableStateOf(false) }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 32.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Empty state header
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = TextTertiary,
                                modifier = Modifier.size(48.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "No Workspace Open",
                                style = MaterialTheme.typography.headlineMedium,
                                color = TextPrimary,
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                    }

                    // Working directory card
                    item {
                        Surface(
                            color = NeuralSurface,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Default.Workspaces, contentDescription = null, tint = ElectricBlue, modifier = Modifier.size(18.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Working Directory", style = MaterialTheme.typography.titleSmall, color = TextSecondary)
                                    Text(
                                        baseDir,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextTertiary,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Cloned repos are organized as subfolders here.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextTertiary,
                                    )
                                    if (workdirError != null) {
                                        Text(workdirError!!, style = MaterialTheme.typography.labelSmall, color = PulsingRed)
                                    }
                                }
                                TextButton(onClick = { workdirPickerLauncher.launch(null) }) {
                                    Text("Change", style = MaterialTheme.typography.labelSmall, color = ElectricBlue)
                                }
                            }
                        }
                    }

                    // Repositories inside the working directory (easy swap)
                    if (repos.isNotEmpty()) {
                        item {
                            Surface(
                                color = NeuralSurface,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text("Repositories (${repos.size})", style = MaterialTheme.typography.titleSmall, color = TextSecondary)
                                    Spacer(Modifier.height(8.dp))
                                    for (ws in repos.take(20)) {
                                        val isGit = ws.gitRemote.isNotBlank()
                                        Surface(
                                            color = NeuralSurfaceVariant,
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 2.dp),
                                            onClick = {
                                                scope.launch {
                                                    val dir = File(ws.rootPath)
                                                    if (dir.exists()) workspaceManager.openRepo(dir)
                                                }
                                            },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Icon(
                                                    if (isGit) Icons.Default.Code else Icons.Default.Folder,
                                                    contentDescription = null,
                                                    tint = if (isGit) TerminalAmber else TextTertiary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(ws.name, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                                                    if (isGit) Text(ws.gitRemote, style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                                                }
                                                IconButton(
                                                    onClick = { repoToDelete = ws },
                                                    modifier = Modifier.size(28.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Default.DeleteOutline,
                                                        contentDescription = "Delete repository",
                                                        tint = PulsingRed,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                                Icon(Icons.Default.ChevronRight, contentDescription = "Open", tint = TextTertiary, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Open folder buttons
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            FilledTonalButton(
                                onClick = { folderPickerLauncher.launch(null) },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MatrixGreen.copy(alpha = 0.15f),
                                    contentColor = MatrixGreen,
                                ),
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Open Folder")
                            }
                            OutlinedButton(
                                onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                            ) {
                                Icon(Icons.Default.NoteAdd, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Select Files")
                            }
                        }
                    }

                    // Divider
                    item {
                        HorizontalDivider(color = GridLine, thickness = 0.5.dp, modifier = Modifier.widthIn(max = 300.dp))
                    }

                    // Clone from GitHub
                    item {
                        var gitUrl by remember { mutableStateOf("") }
                        var cloning by remember { mutableStateOf(false) }
                        var cloneError by remember { mutableStateOf<String?>(null) }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // GitHub token indicator (reactive)
                            val hasToken by app.gitCredentialManager.hasToken.collectAsState()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(bottom = 4.dp),
                            ) {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (hasToken) MatrixGreen else TextTertiary,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    if (hasToken) "GitHub connected" else "No GitHub token",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (hasToken) MatrixGreen else TextTertiary,
                                )
                                TextButton(
                                    onClick = { showGitTokenDialog = true },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        if (hasToken) "Change" else "Setup",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ElectricBlue,
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = gitUrl,
                                onValueChange = { gitUrl = it; cloneError = null },
                                placeholder = { Text("https://github.com/user/repo.git") },
                                label = { Text("Clone from GitHub") },
                                singleLine = true,
                                enabled = !cloning,
                                modifier = Modifier.widthIn(max = 360.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = MatrixGreen.copy(alpha = 0.5f),
                                    cursorColor = MatrixGreen,
                                    unfocusedTextColor = TextPrimary,
                                    focusedTextColor = TextPrimary,
                                ),
                                trailingIcon = {
                                    if (cloning) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                            color = MatrixGreen,
                                        )
                                    } else {
                                        IconButton(
                                            onClick = {
                                                val url = gitUrl.trim()
                                                if (url.isBlank()) return@IconButton
                                                cloning = true; cloneError = null
                                                scope.launch {
                                                    try {
                                                        val result = workspaceManager.cloneGitHubRepo(url)
                                                        if (result.isSuccess) gitUrl = ""
                                                        else cloneError = result.exceptionOrNull()?.message
                                                    } catch (e: Exception) {
                                                        cloneError = e.message ?: "Clone failed"
                                                    } finally { cloning = false }
                                                }
                                            },
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = "Clone", tint = if (gitUrl.isNotBlank()) MatrixGreen else TextTertiary)
                                        }
                                    }
                                },
                            )
                            if (cloneError != null) {
                                Text(cloneError!!, style = MaterialTheme.typography.bodySmall, color = PulsingRed)
                            }
                        }
                    }
                }

                // GitHub token dialog
                if (showGitTokenDialog) {
                    var tokenInput by remember { mutableStateOf(app.gitCredentialManager.getGitHubToken() ?: "") }
                    AlertDialog(
                        onDismissRequest = { showGitTokenDialog = false },
                        containerColor = NeuralSurface,
                        titleContentColor = TextPrimary,
                        textContentColor = TextSecondary,
                        title = { Text("GitHub Token") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Enter a GitHub Personal Access Token (classic) with repo scope. " +
                                    "This token is stored encrypted on-device and used for git operations.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                OutlinedTextField(
                                    value = tokenInput,
                                    onValueChange = { tokenInput = it },
                                    label = { Text("GitHub PAT") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = MatrixGreen.copy(alpha = 0.5f),
                                        cursorColor = MatrixGreen,
                                    ),
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    app.gitCredentialManager.setGitHubToken(tokenInput)
                                    app.refreshGitEnv()
                                    showGitTokenDialog = false
                                },
                            ) { Text("Save", color = MatrixGreen) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showGitTokenDialog = false }) { Text("Cancel") }
                        },
                    )
                }

                // Delete-repository confirmation
                repoToDelete?.let { target ->
                    AlertDialog(
                        onDismissRequest = { repoToDelete = null },
                        containerColor = NeuralSurface,
                        titleContentColor = TextPrimary,
                        textContentColor = TextSecondary,
                        title = { Text("Delete repository?") },
                        text = {
                            Text(
                                "This permanently deletes the folder \"${target.name}\" and all its " +
                                "contents from the working directory. This cannot be undone.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val dir = File(target.rootPath)
                                    repoToDelete = null
                                    scope.launch {
                                        val res = workspaceManager.deleteRepo(dir)
                                        repos = workspaceManager.listRepos()
                                        if (res.isFailure) {
                                            workdirError = res.exceptionOrNull()?.message ?: "Delete failed"
                                        }
                                    }
                                },
                            ) { Text("Delete", color = PulsingRed) }
                        },
                        dismissButton = {
                            TextButton(onClick = { repoToDelete = null }) { Text("Cancel") }
                        },
                    )
                }

            } else {
                // Project view
                WorkspaceProjectView(
                    project = project,
                    isIndexing = workspaceState.isIndexing,
                )
            }

            // FAB for opening another folder — only in the project view, so it never
            // overlaps the clone/download controls on the empty state.
            if (project != null) {
                FloatingActionButton(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                    containerColor = MatrixGreen,
                    contentColor = NeuralBackground,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Open another folder",
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceProjectView(
    project: WorkspaceProject,
    isIndexing: Boolean,
) {
    if (isIndexing) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    color = MatrixGreen,
                    modifier = Modifier.size(48.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Indexing workspace...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            // Project summary card
            Surface(
                color = NeuralSurface,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = MatrixGreen,
                            modifier = Modifier.size(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = project.rootPath.substringAfterLast("/"),
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = project.rootPath,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextTertiary,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        StatChip("${project.fileCount} files", MatrixGreen)
                        StatChip("${project.totalSizeBytes / 1024} KB", ElectricBlue)
                        if (project.languageBreakdown.isNotEmpty()) {
                            val topLang = project.languageBreakdown
                                .maxByOrNull { it.value }
                            if (topLang != null) {
                                StatChip(".${topLang.key}", TerminalAmber)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = GridLine, thickness = 0.5.dp)

            // File list
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                val sortedFiles = project.files
                    .filter { it.isDirectory || it.extension in setOf(
                        "kt", "kts", "java", "xml", "py", "js", "ts",
                        "cpp", "c", "h", "hpp", "go", "rs", "json", "md",
                    ) }

                itemsIndexed(sortedFiles.take(500)) { _, entry ->
                    FileRow(entry, project.rootPath)
                }
            }
        }
    }
}

@Composable
private fun FileRow(entry: FileEntry, rootPath: String) {
    val relativePath = entry.path.removePrefix(rootPath)
    val indent = relativePath.count { it == '/' }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = (8 + indent * 12).dp,
                end = 8.dp,
                top = 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (entry.isDirectory) Icons.Default.Folder
                          else Icons.Default.InsertDriveFile,
            contentDescription = null,
            tint = if (entry.isDirectory) TerminalAmber else TextTertiary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = entry.name,
            style = MaterialTheme.typography.bodySmall,
            color = if (entry.isDirectory) TerminalAmber else TextPrimary,
            fontFamily = FontFamily.Monospace,
        )
        if (!entry.isDirectory && entry.sizeBytes > 0) {
            Spacer(Modifier.weight(1f))
            Text(
                text = "${entry.sizeBytes} B",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
            )
        }
    }
}

@Composable
private fun StatChip(text: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.15f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
