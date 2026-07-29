package com.coding.assistant.ui.navigation

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.*
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.coding.assistant.MainApplication
import com.coding.assistant.agent.AgentLoop
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.permissions.PermissionManager
import com.coding.assistant.permissions.StoragePermissionState
import com.coding.assistant.ui.components.DiffSheet
import com.coding.assistant.ui.components.DiffHunk
import com.coding.assistant.ui.StagedAttachment
import com.coding.assistant.ui.screens.*
import com.coding.assistant.ui.theme.*
import com.coding.assistant.voice.AudioCaptureService
import com.coding.assistant.voice.AudioRecorder

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    data object Chat : Screen("chat", "Chat", Icons.Default.Chat)
    data object Workspace : Screen("workspace", "Workspace", Icons.Default.Folder)
    data object Settings : Screen("settings", "Settings", Icons.Default.Settings)
}

private val bottomNavItems = listOf(Screen.Chat, Screen.Workspace, Screen.Settings)

@Composable
fun AppNavigation(
    app: MainApplication,
    agentLoop: AgentLoop,
) {
    val permissionStatus by app.permissionManager.status.collectAsState()
    val showOnboarding = permissionStatus.storageState == StoragePermissionState.UNKNOWN

    if (showOnboarding) {
        OnboardingScreen(
            onComplete = {  },
        )
    } else {
        MainAppScaffold(
            app = app,
            agentLoop = agentLoop,
        )
    }
}

@Composable
private fun MainAppScaffold(
    app: MainApplication,
    agentLoop: AgentLoop,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showExitDialog by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? Activity
    val keyboardController = LocalSoftwareKeyboardController.current

    val messages by agentLoop.messages.collectAsState()
    val agentState by agentLoop.state.collectAsState()
    val workspaceState by app.workspaceManager.state.collectAsState()
    val gitAutomation = remember { app.workspaceManager.getGitAutomation() }

    val pendingAttachments = remember { mutableStateListOf<StagedAttachment>() }
    var isRecording by remember { mutableStateOf(false) }
    val audioRecorder = remember { AudioRecorder(app) }

    fun handleImport(uri: Uri, kind: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val cr = app.contentResolver
                val name = queryDisplayName(app, uri) ?: "import_${System.currentTimeMillis()}"
                val rootPath = app.workspaceManager.state.value.activeProject?.rootPath
                    ?: app.workspaceManager.getBaseDir().absolutePath
                val destDir = java.io.File(rootPath, "imports").apply { mkdirs() }
                val dest = java.io.File(destDir, name)
                cr.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }

                val ext = name.substringAfterLast('.', "").lowercase()
                val isImage = kind == "photo" || ext in IMAGE_EXTS
                val isAudio = kind == "audio" || ext in AUDIO_EXTS
                val staged = when {
                    isImage -> StagedAttachment(dest.absolutePath, name, "image")
                    isAudio -> StagedAttachment(dest.absolutePath, name, "audio")
                    else -> {
                        val preview = if (ext in TEXT_EXTS && dest.length() in 1..500_000) {
                            runCatching { dest.readText().take(12_000) }.getOrNull()
                        } else null
                        StagedAttachment(dest.absolutePath, name, "file", textPreview = preview)
                    }
                }
                withContext(Dispatchers.Main) { pendingAttachments.add(staged) }
            } catch (_: Exception) { }
        }
    }

    val recordPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted && audioRecorder.start()) isRecording = true }

    fun startRecording() {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            if (audioRecorder.start()) isRecording = true
        } else {
            recordPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun stopRecording() {
        val path = audioRecorder.stop()
        isRecording = false
        if (path != null) {
            pendingAttachments.add(StagedAttachment(path, "recording.wav", "audio"))
        }
    }

    fun sendWithAttachments(text: String) {
        val atts = pendingAttachments.toList()
        pendingAttachments.clear()
        val mediaPaths = atts.filter { it.kind == "image" || it.kind == "audio" }.map { it.path }
        val fileNotes = atts.filter { it.kind == "file" }.map { att ->
            att.textPreview?.let { "Contents of '${att.name}':\n$it" }
                ?: "Imported file '${att.name}' at ${att.path}. Use read_file to inspect it."
        }
        val body = buildString {
            if (text.isNotBlank()) append(text)
            fileNotes.forEach { note -> if (isNotEmpty()) append("\n\n"); append(note) }
            if (isEmpty()) {
                append(
                    when {
                        atts.any { it.kind == "image" } -> "Look at the attached image and describe in detail what you see."
                        atts.any { it.kind == "audio" } -> "Listen to the attached audio: transcribe it and summarize what is said."
                        else -> "Review the attached file."
                    }
                )
            }
        }
        agentLoop.processUserMessage(body, mediaPaths)
    }

    val pendingDiff = agentState.pendingDiff
    val showDiffSheet = pendingDiff != null

    LaunchedEffect(workspaceState.activeProject) {
        val project = workspaceState.activeProject
        if (project != null) {
            val dir = java.io.File(project.rootPath)
            if (dir.isDirectory) app.shell.setWorkingDir(dir)

            agentLoop.updateWorkspaceFileAccess(
                context = app,
                rootUri = project.rootUri,
                rootName = project.rootPath,
            )
            val map = app.workspaceManager.getProjectStructuralMap()
            agentLoop.session.setWorkspaceContext(map)
            android.util.Log.i("Workspace", "context -> " + map.lineSequence().take(6).joinToString(" | "))
            agentLoop.setLinkedWorkspace(project.rootPath.substringAfterLast("/"))
        }
    }

    LaunchedEffect(Unit) {
        scope.launch { app.workspaceManager.restoreLastWorkspace() }
        agentLoop.workspaceContextProvider = { app.workspaceManager.getProjectStructuralMap() }

        val st = agentLoop.engine.state.value
        if (st is LlamaEngine.EngineState.Uninitialized && agentLoop.engine.isModelPresent()) {
            scope.launch { agentLoop.engine.initialize() }
        }
        app.modelManager.ensureMmproj(app.modelManager.currentSelected())
        agentLoop.session.setUserInstructions(app.customInstructions)
    }

    val dlState by com.coding.assistant.downloader.ModelDownloadService.downloadState.collectAsState()
    LaunchedEffect(dlState.isDownloading) {
        if (!dlState.isDownloading && agentLoop.engine.isInitialized() && !agentLoop.engine.multimodalReady) {
            val mmproj = app.modelManager.mmprojPath(app.modelManager.currentSelected())
            if (mmproj != null && java.io.File(mmproj).exists()) {
                agentLoop.engine.initMultimodal(mmproj)
            }
        }
    }

    LaunchedEffect(Unit) {
        AudioCaptureService.utteranceReady.collect { pcmAudio ->
            scope.launch {
                agentLoop.processUserMessage("[Voice input captured: ${pcmAudio.size} samples]")
            }
        }
    }

    BackHandler(enabled = true) {
        when {
            keyboardController != null && isKeyboardVisible(context as? Activity) ->
                keyboardController.hide()
            showExitDialog -> showExitDialog = false
            showModelPicker -> showModelPicker = false
            selectedTab != 0 -> selectedTab = 0
            else -> showExitDialog = true
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            containerColor = NeuralSurface,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Exit VibeCoder?") },
            text = {
                Text("The AI engine will be unloaded and the current session will be lost.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitDialog = false
                        scope.launch {
                            agentLoop.reset()
                        }
                        activity?.finishAndRemoveTask()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = PulsingRed),
                ) { Text("Exit") }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) { Text("Cancel") }
            },
        )
    }

    fun selectAndLoadModel(model: com.coding.assistant.downloader.CatalogModel) {
        app.modelManager.selectModel(model)
        app.modelManager.ensureMmproj(model)
        val path = app.modelManager.getModelFile(model.fileName).absolutePath
        scope.launch { agentLoop.engine.switchModel(path) }
    }

    if (showModelPicker) {
        ModelPickerScreen(
            onBack = { showModelPicker = false },
            onSelectModel = { model -> selectAndLoadModel(model) },
            onDownloadStarted = {
                showModelPicker = false
                selectedTab = 2
            },
        )
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = NeuralSurface,
                contentColor = TextPrimary,
            ) {
                bottomNavItems.forEachIndexed { index, screen ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = {
                            Icon(
                                imageVector = screen.icon,
                                contentDescription = screen.title,
                            )
                        },
                        label = { Text(screen.title) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MatrixGreen,
                            selectedTextColor = MatrixGreen,
                            indicatorColor = MatrixGreen.copy(alpha = 0.15f),
                            unselectedIconColor = TextTertiary,
                            unselectedTextColor = TextTertiary,
                        ),
                    )
                }
            }
        },
        containerColor = NeuralBackground,
    ) { padding ->
        when (selectedTab) {
            0 -> {
                val engineState by agentLoop.engine.state.collectAsState()
                val enginePerf by agentLoop.engine.perf.collectAsState()
                val shellLog by app.shell.log.collectAsState()
                val usage by app.resourceMonitor.usage.collectAsState()
                val sessions by agentLoop.sessions.collectAsState(initial = emptyList())

                fun bindActiveRepo() {
                    val project = workspaceState.activeProject
                    if (project != null) {
                        agentLoop.session.setWorkspaceContext(app.workspaceManager.getProjectStructuralMap())
                        agentLoop.setLinkedWorkspace(project.rootPath.substringAfterLast("/"))
                    }
                }

                LaunchedEffect(agentState.isThinking, agentState.isStreaming) {
                    app.resourceMonitor.setInferenceActive(agentState.isThinking || agentState.isStreaming)
                }
                LaunchedEffect(engineState) {
                    app.resourceMonitor.setBackend(agentLoop.engine.activeBackend)
                    app.resourceMonitor.setTokenCountProvider { agentLoop.engine.getStreamer().tokensProduced }
                }

                ChatScreen(
                messages = messages,
                isThinking = agentState.isThinking,
                currentTool = agentState.currentTool,
                contextUtilization = agentState.contextUtilization,
                contextWindow = agentLoop.engine.contextTokens,
                decodeTps = enginePerf.decodeTps,
                isCompressing = agentState.contextUtilization > 0.85f,
                streamingText = agentState.streamingText,
                isStreaming = agentState.isStreaming,
                runningCommand = agentState.runningCommand,
                thinkingText = agentState.thinkingText,
                engineReady = engineState is LlamaEngine.EngineState.Ready,
                engineLoading = engineState is LlamaEngine.EngineState.Loading,
                engineError = (engineState as? LlamaEngine.EngineState.Error)?.message,
                modelDownloaded = agentLoop.engine.isModelPresent(),
                sessionName = agentState.sessionName,
                linkedWorkspace = agentState.linkedWorkspace,
                savedWorkspaces = app.workspaceManager.getSavedWorkspaces().map { it.name },
                shellLog = shellLog.filter { it.sessionId == agentLoop.sessionId },
                usage = usage,
                sessions = sessions,
                currentSessionId = agentLoop.sessionId,
                onClearShell = {
                    app.shell.killRunning()
                    app.shell.clearLog(agentLoop.sessionId)
                },
                onNewSession = {
                    scope.launch {
                        agentLoop.startNewSession()
                        bindActiveRepo()
                    }
                },
                onSwitchSession = { id -> scope.launch { agentLoop.switchToSession(id) } },
                onRenameSessionId = { id, name -> agentLoop.renameSession(id, name) },
                onCloseSessionId = { id -> scope.launch { agentLoop.closeSession(id) } },
                onImportFile = { uri -> handleImport(uri, "file") },
                onImportPhoto = { uri -> handleImport(uri, "photo") },
                onImportAudio = { uri -> handleImport(uri, "audio") },
                pendingAttachments = pendingAttachments,
                onRemoveAttachment = { i -> if (i in pendingAttachments.indices) pendingAttachments.removeAt(i) },
                isRecording = isRecording,
                onStartRecording = { startRecording() },
                onStopRecording = { stopRecording() },
                onSendMessage = { text ->
                    if (messages.isEmpty() && workspaceState.activeProject != null) {
                        agentLoop.session.setWorkspaceContext(
                            app.workspaceManager.getProjectStructuralMap()
                        )
                    }
                    sendWithAttachments(text)
                },
                onVoiceInput = { AudioCaptureService.startCapture(app) },
                onStopGeneration = { agentLoop.cancelGeneration() },
                onClearContext = {
                    agentLoop.clearContext()
                    app.shell.killRunning()
                    app.shell.clearLog(agentLoop.sessionId)
                },
                onCompressContext = {
                    scope.launch {
                        agentLoop.compressNow()
                    }
                },
                onRenameSession = { agentLoop.renameCurrentSession(it) },
                onCloseSession = { agentLoop.closeCurrentSession() },
                onSetWorkspace = { name ->
                    agentLoop.setLinkedWorkspace(name)
                    val ws = app.workspaceManager.getSavedWorkspaces().find { it.name == name }
                    if (ws != null) {
                        scope.launch {
                            val dir = java.io.File(ws.rootPath)
                            if (dir.exists()) {
                                app.workspaceManager.addDirectory(dir)
                            }
                        }
                    }
                },
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            )
            }

            1 -> WorkspaceScreen(
                modifier = Modifier.padding(padding),
            )

             2 -> {
                val settingsEngineState by agentLoop.engine.state.collectAsState()
                val deviceRamMb = remember {
                    val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                    val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                    (mi.totalMem / (1024 * 1024)).toInt()
                }
                val coder = remember(deviceRamMb) { com.coding.assistant.downloader.ModelCatalog.bestCodingModel(deviceRamMb) }
                val coderDownloaded = app.modelManager.isModelDownloaded(coder.fileName)
                val coderActive = app.modelManager.currentSelected().id == coder.id
                SettingsScreen(
                codingModelName = coder.name.substringBefore(" (NPU)"),
                codingModelDownloaded = coderDownloaded,
                codingModelSizeLabel = "%.1f GB".format(coder.fileSizeBytes / 1_000_000_000.0),
                codingModelActive = coderActive,
                onUseCodingModel = {
                    if (coderDownloaded) {
                        selectAndLoadModel(coder)
                    } else {
                        com.coding.assistant.downloader.ModelDownloadService.startDownload(
                            app, coder.hfRepo, coder.fileName, coder.mmprojRepo, coder.mmprojFile,
                        )
                        app.modelManager.selectModel(coder)
                    }
                },
                engineState = settingsEngineState,
                onLoadModel = {
                    scope.launch {
                        val path = app.modelManager.selectedModelPath()
                        if (agentLoop.engine.currentModelPath != path) {
                            agentLoop.engine.switchModel(path)
                        } else {
                            agentLoop.engine.initialize()
                        }
                    }
                },
                onUnloadModel = { scope.launch { agentLoop.engine.release() } },
                onBrowseModels = { showModelPicker = true },
                autoCommitEnabled = gitAutomation.autoCommitEnabled,
                lastCommitMessage = gitAutomation.getLastCommitSummary(),
                onToggleAutoCommit = { gitAutomation.toggleAutoCommit(it) },
                initialInstructions = app.customInstructions,
                onSaveInstructions = { text ->
                    app.customInstructions = text
                    agentLoop.session.setUserInstructions(text)
                },
                modifier = Modifier.padding(padding),
            )
        }
    }
    }

    DiffSheet(
        visible = showDiffSheet,
        diffHunks = pendingDiff?.diffHunks ?: emptyList(),
        onApprove = { agentLoop.approveDiff(true) },
        onReject = { agentLoop.approveDiff(false) },
        onDismiss = { agentLoop.approveDiff(false) },
    )
}

private val TEXT_EXTS = setOf(
    "txt", "md", "markdown", "json", "yaml", "yml", "xml", "csv", "tsv", "log", "ini",
    "conf", "cfg", "toml", "properties", "gradle", "kt", "kts", "java", "py", "js", "ts",
    "tsx", "jsx", "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "php", "sh", "bash",
    "html", "htm", "css", "scss", "sql", "env", "gitignore", "dockerfile",
)

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "bmp", "gif", "webp", "tga", "ppm", "pgm")
private val AUDIO_EXTS = setOf("wav", "mp3", "flac", "ogg", "m4a", "aac")

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }
}

private fun isKeyboardVisible(activity: Activity?): Boolean {
    if (activity == null) return false
    val insets = WindowInsetsCompat.Type.ime()
    val rootView = activity.window.decorView
    val compat = WindowInsetsCompat.toWindowInsetsCompat(rootView.rootWindowInsets, rootView)
    val imeHeight = compat.getInsets(insets).bottom
    return imeHeight > 0
}
