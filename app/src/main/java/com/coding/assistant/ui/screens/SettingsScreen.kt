package com.coding.assistant.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.MainApplication
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.downloader.ImportState
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.permissions.PermissionTier
import com.coding.assistant.ui.components.AutoGitToggle
import com.coding.assistant.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    engineState: LlamaEngine.EngineState = LlamaEngine.EngineState.Uninitialized,
    onLoadModel: () -> Unit = {},
    onUnloadModel: () -> Unit = {},
    onBrowseModels: () -> Unit = {},
    autoCommitEnabled: Boolean = false,
    lastCommitMessage: String? = null,
    onToggleAutoCommit: (Boolean) -> Unit = {},
    initialInstructions: String = "",
    onSaveInstructions: (String) -> Unit = {},
    codingModelName: String = "",
    codingModelDownloaded: Boolean = false,
    codingModelSizeLabel: String = "",
    codingModelActive: Boolean = false,
    onUseCodingModel: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MainApplication
    val permissionStatus by app.permissionManager.status.collectAsState()
    val downloadState by ModelDownloadService.downloadState.collectAsState()
    val importState by app.modelManager.importState.collectAsState()

    val scope = rememberCoroutineScope()

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                app.modelManager.importModel(uri)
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
                            imageVector = Icons.Default.Settings,
                            contentDescription = null,
                            tint = MatrixGreen,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = NeuralBackground,
                ),
            )
            HorizontalDivider(color = GridLine, thickness = 0.5.dp)
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Model Management card — reflects the currently SELECTED model.
            val selectedModel by app.modelManager.selectedModel.collectAsState()
            val selectedFile = app.modelManager.getModelFile(selectedModel.fileName)
            val selectedDownloaded = selectedFile.exists() && selectedFile.length() > 0
            val allReady = selectedDownloaded   // gate download/delete/load on the selected model
            val isLoaded = engineState is LlamaEngine.EngineState.Ready
            val isLoading = engineState is LlamaEngine.EngineState.Loading

            SettingsCard(
                title = "Model Management",
                icon = Icons.Default.Memory,
            ) {
                if (downloadState.isDownloading) {
                    DownloadProgressSection(downloadState = downloadState)
                } else if (importState.isImporting) {
                    ImportProgressSection(importState = importState)
                } else {
                    ModelStatusRow(
                        label = "Status",
                        value = when {
                            isLoading -> "Loading…"
                            isLoaded -> "Loaded ✓"
                            selectedDownloaded -> "Ready to load"
                            else -> "Not downloaded"
                        },
                        valueColor = when {
                            isLoaded -> MatrixGreen
                            selectedDownloaded -> TerminalAmber
                            else -> PulsingRed
                        },
                    )
                    ModelStatusRow(
                        label = selectedModel.name,
                        value = if (selectedDownloaded) "✓ ${formatSize(selectedFile.length())}" else "✗ Missing",
                        valueColor = if (selectedDownloaded) MatrixGreen else PulsingRed,
                    )

                    Spacer(Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onBrowseModels,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MatrixGreen,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.GridView,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Browse All Models")
                    }

                    Spacer(Modifier.height(12.dp))

                    var showDeleteConfirm by remember { mutableStateOf(false) }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (allReady) {
                            Button(
                                onClick = { showDeleteConfirm = true },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PulsingRed,
                                    contentColor = NeuralBackground,
                                ),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Delete", maxLines = 1)
                            }
                        } else {
                            Button(
                                onClick = {
                                    ModelDownloadService.startDownload(
                                        context, selectedModel.hfRepo, selectedModel.fileName,
                                        selectedModel.mmprojRepo, selectedModel.mmprojFile,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                enabled = !downloadState.isDownloading,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MatrixGreen,
                                    contentColor = NeuralBackground,
                                ),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Download")
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf(
                                        "application/octet-stream",
                                        "*/*",
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !importState.isImporting,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ElectricBlue,
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Import")
                        }
                    }

                    // Delete confirmation dialog
                    if (showDeleteConfirm) {
                        AlertDialog(
                            onDismissRequest = { showDeleteConfirm = false },
                            title = { Text("Delete Model") },
                            text = {
                                Text("This will permanently delete the model from your device. " +
                                     "You will need to download it again to use the AI assistant. Continue?")
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        app.modelManager.deleteModel(selectedModel.fileName)
                                        showDeleteConfirm = false
                                    },
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = PulsingRed,
                                    ),
                                ) {
                                    Text("Delete")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showDeleteConfirm = false }) {
                                    Text("Cancel")
                                }
                            },
                            containerColor = NeuralSurface,
                            titleContentColor = TextPrimary,
                            textContentColor = TextSecondary,
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = GridLine, thickness = 0.5.dp)
                    Spacer(Modifier.height(12.dp))

                    val engineStatusText: String
                    val engineStatusColor: androidx.compose.ui.graphics.Color
                    when (engineState) {
                        is LlamaEngine.EngineState.Ready -> {
                            engineStatusText = "Loaded"
                            engineStatusColor = MatrixGreen
                        }
                        is LlamaEngine.EngineState.Loading -> {
                            engineStatusText = "Loading..."
                            engineStatusColor = TerminalAmber
                        }
                        is LlamaEngine.EngineState.Error -> {
                            engineStatusText = "Error: ${engineState.message}"
                            engineStatusColor = PulsingRed
                        }
                        is LlamaEngine.EngineState.Uninitialized -> {
                            engineStatusText = "Not loaded"
                            engineStatusColor = TextTertiary
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Engine",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                        Text(
                            text = engineStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = engineStatusColor,
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Button(
                        onClick = {
                            when (engineState) {
                                is LlamaEngine.EngineState.Ready -> onUnloadModel()
                                else -> onLoadModel()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = when (engineState) {
                            is LlamaEngine.EngineState.Loading -> false
                            else -> true
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (engineState) {
                                is LlamaEngine.EngineState.Ready -> PulsingRed
                                else -> MatrixGreen
                            },
                            contentColor = NeuralBackground,
                            disabledContainerColor = NeuralSurfaceVariant,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(
                            imageVector = when (engineState) {
                                is LlamaEngine.EngineState.Ready -> Icons.Default.Stop
                                else -> Icons.Default.PlayArrow
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when (engineState) {
                                is LlamaEngine.EngineState.Ready -> "Unload"
                                is LlamaEngine.EngineState.Loading -> "Loading..."
                                else -> "Load"
                            }
                        )
                    }

                    if (engineState is LlamaEngine.EngineState.Error) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = PulsingRed.copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = "Engine error: ${engineState.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = PulsingRed,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    if (downloadState.isComplete) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MatrixGreen.copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = "✓ Download complete! Tap Load to activate the model.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MatrixGreen,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    if (downloadState.error != null) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = PulsingRed.copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = "Error: ${downloadState.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = PulsingRed,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    if (importState.error != null) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = PulsingRed.copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = "Import error: ${importState.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = PulsingRed,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    if (importState.success) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MatrixGreen.copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = "✓ Model imported successfully! Tap Load to activate.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MatrixGreen,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }

            // Best-for-Coding card — one-tap switch to a dedicated coding model. Gemma-E4B
            // is weak at multi-step file/tool coding; a Qwen coder is far more reliable.
            if (codingModelName.isNotBlank() && !codingModelActive) {
                SettingsCard(title = "Best for Coding", icon = Icons.Default.Code) {
                    Text(
                        text = "For reliable \"build me an app\" tasks, use a dedicated coding model. " +
                            "$codingModelName follows multi-step file/tool tasks far better than the " +
                            "default on the same NPU.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onUseCodingModel,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !downloadState.isDownloading,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricBlue,
                            contentColor = NeuralBackground,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(
                            imageVector = if (codingModelDownloaded) Icons.Default.PlayArrow else Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (codingModelDownloaded) "Use $codingModelName"
                            else "Download $codingModelName${if (codingModelSizeLabel.isNotBlank()) " ($codingModelSizeLabel)" else ""}"
                        )
                    }
                }
            }

            // Custom Instructions card — the user's own persistent system instructions,
            // folded into the hidden system prompt fed to every model.
            var instructionsText by remember(initialInstructions) { mutableStateOf(initialInstructions) }
            var instructionsSaved by remember { mutableStateOf(false) }
            SettingsCard(title = "Custom Instructions", icon = Icons.Default.Edit) {
                Text(
                    text = "Your own instructions, added to every model's hidden system prompt and kept " +
                        "until you change them. e.g. \"Always write TypeScript\", \"Prefer functional " +
                        "style\", \"Explain your plan before coding\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = instructionsText,
                    onValueChange = { instructionsText = it; instructionsSaved = false },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    placeholder = { Text("Instructions the model should always follow…") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MatrixGreen,
                        unfocusedBorderColor = NeuralSurfaceVariant,
                        cursorColor = MatrixGreen,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { onSaveInstructions(instructionsText.trim()); instructionsSaved = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MatrixGreen,
                        contentColor = NeuralBackground,
                    ),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (instructionsSaved) "Saved ✓" else "Save Instructions")
                }
            }

            // Permission status card
            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val granted = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    android.os.Environment.isExternalStorageManager()
                } else {
                    result.resultCode == android.app.Activity.RESULT_OK
                }
                app.permissionManager.onPermissionResult(granted)
            }

            SettingsCard(
                title = "Storage Permissions",
                icon = Icons.Default.Storage,
            ) {
                Text(
                    text = permissionStatus.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { app.permissionManager.requestAcceptTier(permissionLauncher) },
                        modifier = Modifier.weight(1f),
                        enabled = !permissionStatus.canAccessGlobalStorage,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MatrixGreen),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Accept", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.permissionManager.requestAutoTier() }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = permissionStatus.shizukuAvailable && !permissionStatus.canAccessGlobalStorage,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricBlue),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Auto", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { app.permissionManager.enableBypassMode() },
                        modifier = Modifier.weight(1f),
                        enabled = !permissionStatus.canAccessGlobalStorage && !permissionStatus.shizukuAvailable,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalAmber),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Bypass", maxLines = 1)
                    }
                }

                if (permissionStatus.canAccessGlobalStorage) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MatrixGreen.copy(alpha = 0.1f),
                    ) {
                        Text(
                            text = "✓ Full storage access granted",
                            style = MaterialTheme.typography.bodySmall,
                            color = MatrixGreen,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }

                if (permissionStatus.shizukuAvailable) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = ElectricBlue.copy(alpha = 0.1f),
                    ) {
                        Text(
                            text = "Shizuku service available — auto-permission ready",
                            style = MaterialTheme.typography.bodySmall,
                            color = ElectricBlue,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }

                if (permissionStatus.rootAvailable) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = TerminalAmber.copy(alpha = 0.1f),
                    ) {
                        Text(
                            text = "Root access detected — KernelSU available",
                            style = MaterialTheme.typography.bodySmall,
                            color = TerminalAmber,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }

            // NPU / Model settings
            SettingsCard(
                title = "Model & Acceleration",
                icon = Icons.Default.Memory,
            ) {
                SettingsRow(
                    label = "Model",
                    value = "Gemma 4 E4B (QAT)",
                )
                SettingsRow(
                    label = "Runtime",
                    value = "LiteRT-LM + QNN HTP",
                )
                SettingsRow(
                    label = "Chipset",
                    value = "Snapdragon 8 Elite Gen 5",
                )
                SettingsRow(
                    label = "NPU",
                    value = "Hexagon (0.80V undervolt)",
                )
                SettingsRow(
                    label = "Context",
                    value = "128K tokens",
                )
                SettingsRow(
                    label = "Quantization",
                    value = "W4A16 per-block",
                )
            }

            // Workspace settings
            SettingsCard(
                title = "Workspace",
                icon = Icons.Default.Folder,
            ) {
                val wsState by app.workspaceManager.state.collectAsState()
                if (wsState.activeProject != null) {
                    SettingsRow(
                        label = "Active",
                        value = wsState.activeProject!!.rootPath.substringAfterLast("/"),
                    )
                    SettingsRow(
                        label = "Files indexed",
                        value = "${wsState.activeProject!!.fileCount}",
                    )
                } else {
                    Text(
                        text = "No active workspace",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextTertiary,
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                AutoGitToggle(
                    autoCommitEnabled = autoCommitEnabled,
                    onToggle = onToggleAutoCommit,
                    lastCommitMessage = lastCommitMessage,
                )
            }

            // Sandbox info (bypass mode)
            if (permissionStatus.sandboxMode) {
                SettingsCard(
                    title = "Sandbox Mode",
                    icon = Icons.Default.Shield,
                ) {
                    val sandbox = app.bypassController.sandboxPath
                    Text(
                        text = sandbox.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = TextSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Size: ${app.bypassController.sandboxSizeBytes() / 1024} KB",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextTertiary,
                    )
                }
            }

            // About
            SettingsCard(
                title = "About",
                icon = Icons.Default.Info,
            ) {
                Text(
                    text = "VibeCoder v1.0.0",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                )
                Text(
                    text = "On-Device AI Coding Agent\n" +
                           "Gemma 4 E4B • LiteRT-LM • QNN NPU",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = NeuralSurface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MatrixGreen,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                )
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingsRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = TextPrimary,
        )
    }
}

@Composable
private fun ModelStatusRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun DownloadProgressSection(downloadState: ModelDownloadService.DownloadState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = downloadState.statusText,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
        )
        LinearProgressIndicator(
            progress = { downloadState.overallProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = MatrixGreen,
            trackColor = NeuralSurfaceVariant,
        )
        Text(
            text = "${formatSize(downloadState.bytesDownloaded)} / ${formatSize(downloadState.totalBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
        )
        if (downloadState.currentFile.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = downloadState.currentFile,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${(downloadState.fileProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextTertiary,
                )
            }
        }
    }
}

@Composable
private fun ImportProgressSection(importState: ImportState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = importState.statusText,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
        )
        if (importState.progress > 0f) {
            LinearProgressIndicator(
                progress = { importState.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = ElectricBlue,
                trackColor = NeuralSurfaceVariant,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = ElectricBlue,
                trackColor = NeuralSurfaceVariant,
            )
        }
    }
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }
}
