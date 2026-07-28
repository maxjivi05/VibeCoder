package com.coding.assistant.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.MainApplication
import com.coding.assistant.downloader.CatalogModel
import com.coding.assistant.downloader.DeviceCompatChecker
import com.coding.assistant.downloader.ModelCatalog
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.theme.*
import com.coding.assistant.workspace.WorkspaceManager
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerScreen(
    onBack: () -> Unit,
    onDownloadStarted: () -> Unit = {},
    onSelectModel: (CatalogModel) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MainApplication
    val compatChecker = remember { DeviceCompatChecker(context) }
    val compabilities = remember { compatChecker.getCapabilities() }
    val bestModels = remember { compatChecker.bestForDevice().take(3) }
    val selectedActive by app.modelManager.selectedModel.collectAsState()
    // Bumped after a delete so the downloaded/installed state recomputes.
    var refreshTick by remember { mutableIntStateOf(0) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedFamily by remember { mutableStateOf<String?>(null) }
    var selectedModel by remember { mutableStateOf<CatalogModel?>(null) }

    val families = remember { ModelCatalog.families }

    val displayModels = remember(searchQuery, selectedFamily) {
        val fromSearch = if (searchQuery.isBlank()) ModelCatalog.models
                         else ModelCatalog.search(searchQuery)
        if (selectedFamily != null) fromSearch.filter { it.family == selectedFamily }
        else fromSearch
    }

    Scaffold(
        modifier = modifier,
        containerColor = NeuralBackground,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ModelTraining,
                            contentDescription = null,
                            tint = MatrixGreen,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Model Hub",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = TextSecondary)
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
                .padding(padding),
        ) {
            // Device info chip
            Surface(
                color = NeuralSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("Device: ${compabilities.socName}", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("RAM: ${compabilities.totalRamMb}MB", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text("Free: ${compabilities.availableRamMb}MB", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        if (compabilities.hasNpu) {
                            Surface(color = MatrixGreen.copy(alpha = 0.15f), shape = RoundedCornerShape(4.dp)) {
                                Text(" NPU ", style = MaterialTheme.typography.labelSmall, color = MatrixGreen, modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                    }
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search models...") },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MatrixGreen.copy(alpha = 0.5f),
                    cursorColor = MatrixGreen,
                    unfocusedTextColor = TextPrimary,
                    focusedTextColor = TextPrimary,
                ),
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear", tint = TextTertiary)
                        }
                    }
                },
            )

            // Family filter chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedFamily == null,
                        onClick = { selectedFamily = null },
                        label = { Text("All", style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MatrixGreen.copy(alpha = 0.2f),
                            selectedLabelColor = MatrixGreen,
                        ),
                    )
                }
                items(families) { family ->
                    FilterChip(
                        selected = selectedFamily == family,
                        onClick = { selectedFamily = if (selectedFamily == family) null else family },
                        label = { Text(family, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MatrixGreen.copy(alpha = 0.2f),
                            selectedLabelColor = MatrixGreen,
                        ),
                    )
                }
            }

            // Best for device section
            if (searchQuery.isBlank() && selectedFamily == null) {
                Surface(
                    color = MatrixGreen.copy(alpha = 0.05f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Default.Star, contentDescription = null, tint = TerminalAmber, modifier = Modifier.size(14.dp))
                            Text("Recommended for this device", style = MaterialTheme.typography.labelSmall, color = TerminalAmber)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (m in bestModels) {
                                AssistChip(
                                    onClick = { selectedModel = m },
                                    label = { Text(m.name.split(" ").take(2).joinToString(" "), style = MaterialTheme.typography.labelSmall) },
                                    colors = AssistChipDefaults.assistChipColors(
                                        containerColor = NeuralSurfaceVariant,
                                        labelColor = MatrixGreen,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            // Model count
            Text(
                text = "${displayModels.size} models",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            // Model list
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(displayModels, key = { it.id }) { model ->
                    ModelCard(
                        model = model,
                        compat = compatChecker.isCompatible(model, compabilities),
                        isDownloaded = app.modelManager.isModelDownloaded(model.fileName),
                        onClick = { selectedModel = model },
                    )
                }
            }
        }
    }

    // Model detail dialog
    val detail = selectedModel
    if (detail != null) {
        refreshTick // read so delete triggers recomposition of isDownloaded
        ModelDetailDialog(
            model = detail,
            compat = compatChecker.isCompatible(detail, compabilities),
            isDownloaded = app.modelManager.isModelDownloaded(detail.fileName),
            isSelected = selectedActive.id == detail.id,
            onDismiss = { selectedModel = null },
            onDownload = {
                selectedModel = null
                ModelDownloadService.startDownload(
                    context, detail.hfRepo, detail.fileName, detail.mmprojRepo, detail.mmprojFile,
                )
                onDownloadStarted()
            },
            onSelect = {
                selectedModel = null
                onSelectModel(detail)   // persist + reload engine + leave the picker
                onBack()
            },
            onDelete = {
                app.modelManager.deleteModel(detail.fileName)
                refreshTick++
                selectedModel = null
            },
        )
    }
}

@Composable
private fun ModelCard(
    model: CatalogModel,
    compat: com.coding.assistant.downloader.Compatibility,
    isDownloaded: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = NeuralSurface,
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Family icon
            Surface(
                color = when (model.family) {
                    "Gemma" -> MatrixGreen.copy(alpha = 0.15f)
                    "Phi" -> ElectricBlue.copy(alpha = 0.15f)
                    "Qwen" -> CyberPurple.copy(alpha = 0.15f)
                    "SmolLM" -> TerminalAmber.copy(alpha = 0.15f)
                    "Mistral" -> PulsingRed.copy(alpha = 0.15f)
                    "OLMo" -> NeonCyan.copy(alpha = 0.15f)
                    "DeepSeek" -> TerminalAmber.copy(alpha = 0.15f)
                    "MiniCPM" -> ElectricBlue.copy(alpha = 0.15f)
                    else -> MatrixGreen.copy(alpha = 0.15f)
                },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when (model.family) {
                            "Gemma" -> Icons.Default.PlayArrow
                            "Phi" -> Icons.Default.AutoFixHigh
                            "Qwen" -> Icons.Default.Psychology
                            "SmolLM" -> Icons.Default.Whatshot
                            "Mistral" -> Icons.Default.AcUnit
                            "OLMo" -> Icons.Default.Eco
                            "DeepSeek" -> Icons.Default.Explore
                            else -> Icons.Default.ModelTraining
                        },
                        contentDescription = null,
                        tint = when (model.family) {
                            "Gemma" -> MatrixGreen
                            "Phi" -> ElectricBlue
                            "Qwen" -> CyberPurple
                            "SmolLM" -> TerminalAmber
                            "Mistral" -> PulsingRed
                            "OLMo" -> NeonCyan
                            "DeepSeek" -> TerminalAmber
                            else -> MatrixGreen
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isDownloaded) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Downloaded",
                            tint = MatrixGreen,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${model.parameterCount} · ${model.quantization} · ${model.contextSize / 1024}K ctx",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                    maxLines = 1,
                )
            }

            // Size + compatibility badge
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatSize(model.fileSizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                if (compat.compatible) {
                    Surface(
                        color = MatrixGreen.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = "✓",
                            style = MaterialTheme.typography.labelSmall,
                            color = MatrixGreen,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                } else {
                    Surface(
                        color = PulsingRed.copy(alpha = 0.1f),
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = "✗",
                            style = MaterialTheme.typography.labelSmall,
                            color = PulsingRed,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelDetailDialog(
    model: CatalogModel,
    compat: com.coding.assistant.downloader.Compatibility,
    isDownloaded: Boolean,
    isSelected: Boolean,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeuralSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Default.ModelTraining,
                    contentDescription = null,
                    tint = MatrixGreen,
                    modifier = Modifier.size(20.dp),
                )
                Text(model.name, color = TextPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(model.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)

                HorizontalDivider(color = GridLine, thickness = 0.5.dp)

                DetailRow("Family", model.family)
                DetailRow("Parameters", model.parameterCount)
                DetailRow("Quantization", model.quantization)
                DetailRow("Context", "${model.contextSize} tokens")
                DetailRow("File size", formatSize(model.fileSizeBytes))
                DetailRow("Min RAM", "${model.minRamMb}MB")
                DetailRow("License", model.license)
                DetailRow("Backends", model.supportedBackends.joinToString(", ").uppercase())

                HorizontalDivider(color = GridLine, thickness = 0.5.dp)

                if (compat.compatible) {
                    Surface(color = MatrixGreen.copy(alpha = 0.1f), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "Compatible: ${compat.reason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MatrixGreen,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                } else {
                    Surface(color = PulsingRed.copy(alpha = 0.1f), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "Not compatible: ${compat.reason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = PulsingRed,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (isDownloaded) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = onDelete) { Text("Delete", color = PulsingRed) }
                    TextButton(onClick = onSelect, enabled = !isSelected) {
                        Text(
                            if (isSelected) "Selected ✓" else "Select",
                            color = if (isSelected) TextTertiary else MatrixGreen,
                        )
                    }
                }
            } else {
                TextButton(onClick = onDownload, enabled = compat.compatible) {
                    Text(
                        if (compat.compatible) "Download" else "Incompatible",
                        color = if (compat.compatible) MatrixGreen else TextTertiary,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextTertiary)
        Text(value, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
    }
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1_000_000_000 -> "${"%.1f".format(bytes / 1_000_000_000f)}GB"
        bytes >= 1_000_000 -> "${"%.0f".format(bytes / 1_000_000f)}MB"
        bytes >= 1_000 -> "${"%.0f".format(bytes / 1_000f)}KB"
        else -> "$bytes B"
    }
}
