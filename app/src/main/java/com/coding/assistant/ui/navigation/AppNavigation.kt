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
            onComplete = { /* permission granted, proceed */ },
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

    // Attachments the user has picked but not yet sent (shown as chips over the input).
    val pendingAttachments = remember { mutableStateListOf<StagedAttachment>() }
    var isRecording by remember { mutableStateOf(false) }
    val audioRecorder = remember { AudioRecorder(app) }

    // Copy a picked file into the workspace and STAGE it (do not send yet). The user
    // sends it — with any typed text — via the input's Send button.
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
                        // Text files: capture a content preview to inline into the message.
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

    // --- Voice recording (Record Audio): capture a WAV clip, stage it on stop ---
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

    // Build the message + media list from the typed text and staged attachments, send,
    // then clear the staging area.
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

    // Diff sheet visibility
    val pendingDiff = agentState.pendingDiff
    val showDiffSheet = pendingDiff != null

    // When a repo/folder is opened in Workspace, make it the folder the Chat session
    // works in: point the tools at it and feed its structure to the session context.
    LaunchedEffect(workspaceState.activeProject) {
        val project = workspaceState.activeProject
        if (project != null) {
            // Point the shell's cwd at the picked repo so `pwd`, relative shell commands,
            // and file tools all operate inside it (robust even if the project was restored
            // on restart or opened via a path that didn't set the cwd).
            val dir = java.io.File(project.rootPath)
            if (dir.isDirectory) app.shell.setWorkingDir(dir)

            agentLoop.updateWorkspaceFileAccess(
                context = app,
                rootUri = project.rootUri,
                rootName = project.rootPath,
            )
            val map = app.workspaceManager.getProjectStructuralMap()
            agentLoop.session.setWorkspaceContext(map)
            // Log the repo identity the model is actually given, so a "it doesn't know my
            // repo" report can be diagnosed straight from logcat.
            android.util.Log.i("Workspace", "context -> " + map.lineSequence().take(6).joinToString(" | "))
            agentLoop.setLinkedWorkspace(project.rootPath.substringAfterLast("/"))
        }
    }

    // Auto-load the model on startup if it's downloaded, so the user doesn't have to
    // go to Settings and tap Load every time.
    LaunchedEffect(Unit) {
        // Re-open the workspace the user last had active. Without this the chat starts every
        // cold launch with no project — so the assistant is told "No active workspace" and
        // reports that no repository is linked, even though one is set up.
        scope.launch { app.workspaceManager.restoreLastWorkspace() }
        // Keep the repo description live: re-read at the start of each turn, so opening a
        // repo or switching branch mid-conversation is reflected immediately.
        agentLoop.workspaceContextProvider = { app.workspaceManager.getProjectStructuralMap() }

        val st = agentLoop.engine.state.value
        if (st is LlamaEngine.EngineState.Uninitialized && agentLoop.engine.isModelPresent()) {
            scope.launch { agentLoop.engine.initialize() }
        }
        // Repair path: if the selected model is multimodal but its projector never got
        // downloaded (e.g. installed before mmproj support), fetch it now so image/audio
        // analysis works instead of silently faking descriptions.
        app.modelManager.ensureMmproj(app.modelManager.currentSelected())
        // Apply the user's saved custom instructions into the system prompt.
        agentLoop.session.setUserInstructions(app.customInstructions)
    }

    // When a download finishes, if the selected model's projector is now present but the
    // (already-loaded) engine hasn't picked it up, enable multimodal live — no reload needed.
    val dlState by com.coding.assistant.downloader.ModelDownloadService.downloadState.collectAsState()
    LaunchedEffect(dlState.isDownloading) {
        if (!dlState.isDownloading && agentLoop.engine.isInitialized() && !agentLoop.engine.multimodalReady) {
            val mmproj = app.modelManager.mmprojPath(app.modelManager.currentSelected())
            if (mmproj != null && java.io.File(mmproj).exists()) {
                agentLoop.engine.initMultimodal(mmproj)
            }
        }
    }

    // Voice utterance subscription
    LaunchedEffect(Unit) {
        AudioCaptureService.utteranceReady.collect { pcmAudio ->
            scope.launch {
                agentLoop.processUserMessage("[Voice input captured: ${pcmAudio.size} samples]")
            }
        }
    }

    // Back handler: unwind one screen at a time — dismiss the keyboard, close an open
    // dialog/picker, drop back to the Chat tab — and only prompt to exit once we're on
    // the main Chat screen with nothing else open.
    BackHandler(enabled = true) {
        when {
            keyboardController != null && isKeyboardVisible(context as? Activity) ->
                keyboardController.hide()
            showExitDialog -> showExitDialog = false
            showModelPicker -> showModelPicker = false
            selectedTab != 0 -> selectedTab = 0            // Workspace/Settings → Chat
            else -> showExitDialog = true                  // on Chat, nothing open → exit
        }
    }

    // Exit confirmation dialog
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

    // Persist the chosen model and hot-swap the engine to it (unload current, load new).
    fun selectAndLoadModel(model: com.coding.assistant.downloader.CatalogModel) {
        app.modelManager.selectModel(model)
        // Make sure this model's multimodal projector is present (fetch if missing) so
        // image/audio analysis works once it loads.
        app.modelManager.ensureMmproj(model)
        val path = app.modelManager.getModelFile(model.fileName).absolutePath
        scope.launch { agentLoop.engine.switchModel(path) }
    }

    if (showModelPicker) {
        ModelPickerScreen(
            onBack = { showModelPicker = false },
            onSelectModel = { model -> selectAndLoadModel(model) },
            // Starting a download drops you on the Settings tab so you can watch its progress.
            onDownloadStarted = {
                showModelPicker = false
                selectedTab = 2   // Settings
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

                // Point a freshly started session at the currently-open repo folder.
                fun bindActiveRepo() {
                    val project = workspaceState.activeProject
                    if (project != null) {
                        agentLoop.session.setWorkspaceContext(app.workspaceManager.getProjectStructuralMap())
                        agentLoop.setLinkedWorkspace(project.rootPath.substringAfterLast("/"))
                    }
                }

                // Feed the NPU/GPU proxy with whether the model is actively generating.
                LaunchedEffect(agentState.isThinking, agentState.isStreaming) {
                    app.resourceMonitor.setInferenceActive(agentState.isThinking || agentState.isStreaming)
                }
                // Reflect the real compute backend so the gauges aren't misleading, and
                // feed the gauge the real token-output counter so NPU% tracks actual DSP work.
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
                // Only the top inset here — ChatScreen extends under the bottom nav so
                // its input can sit flush on the keyboard (its input bar handles the
                // bottom nav + IME insets itself).
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            )
            }

            1 -> WorkspaceScreen(
                modifier = Modifier.padding(padding),
            )

             2 -> {
                val settingsEngineState by agentLoop.engine.state.collectAsState()
                // The best coding model that fits this device's RAM — offered as a one-tap switch.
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
                        app.modelManager.selectModel(coder)  // load it once the download finishes
                    }
                },
                engineState = settingsEngineState,
                onLoadModel = {
                    scope.launch {
                        // Load whatever model is currently selected (switch if it differs).
                        val path = app.modelManager.selectedModelPath()
                        if (agentLoop.engine.currentModelPath != path) {
                            agentLoop.engine.switchModel(path)
                        } else {
                            agentLoop.engine.initialize()
                        }
                    }
                },
                // release() suspends until any in-flight generation has stopped, so the
                // native session can't be freed while a decode loop is still using it.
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

    // Diff approval sheet — shown over everything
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

// Media the mmproj can encode: stb_image formats (vision) and miniaudio formats (audio).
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
