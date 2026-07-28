package com.coding.assistant.ui.screens

import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.coding.assistant.MainApplication
import com.coding.assistant.permissions.PermissionTier
import com.coding.assistant.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MainApplication
    val permissionManager = app.permissionManager
    val scope = rememberCoroutineScope()
    var currentStep by remember { mutableIntStateOf(0) }

    val manageStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true
        permissionManager.onPermissionResult(granted)
        if (granted) onComplete()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Logo area
            Text(
                text = "</>",
                style = MaterialTheme.typography.displayLarge,
                color = MatrixGreen,
            )

            Text(
                text = "VibeCoder",
                style = MaterialTheme.typography.headlineLarge,
                color = TextPrimary,
            )

            Text(
                text = "On-Device AI Coding Agent",
                style = MaterialTheme.typography.titleMedium,
                color = TextSecondary,
            )

            Spacer(Modifier.height(16.dp))

            // Permission tier selection
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = NeuralSurface),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = "Choose Permission Mode",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )

                    Text(
                        text = "VibeCoder needs file access to edit code across your device. " +
                               "Select your preferred access method:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )

                    // Accept Tier
                    PermissionOptionCard(
                        title = "Accept — Full Storage Access",
                        description = "Prompts Android's system dialog for " +
                                       "Manage All Files permission. Recommended for most users.",
                        accentColor = MatrixGreen,
                        icon = "✓",
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
                                ).apply {
                                    data = android.net.Uri.parse("package:${context.packageName}")
                                }
                                manageStorageLauncher.launch(intent)
                            } else {
                                onComplete()
                            }
                        },
                    )

                    // Auto Tier
                    PermissionOptionCard(
                        title = "Auto — Shizuku / Root",
                        description = "Automatically grants permissions via Shizuku API " +
                                       "or KernelSU. Requires prior setup.",
                        accentColor = ElectricBlue,
                        icon = "⚡",
                        onClick = {
                            scope.launch {
                                val ok = permissionManager.requestAutoTier()
                                if (ok) onComplete()
                            }
                        },
                    )

                    // Bypass Tier
                    PermissionOptionCard(
                        title = "Bypass — Sandbox Mode",
                        description = "Scope the agent to the app's internal sandbox. " +
                                       "No system permissions required.",
                        accentColor = TerminalAmber,
                        icon = "⊘",
                        onClick = {
                            permissionManager.enableBypassMode()
                            onComplete()
                        },
                    )
                }
            }

            Spacer(Modifier.height(32.dp))

            Text(
                text = "Powered by Gemma 4 E4B • LiteRT-LM • Snapdragon 8 Elite",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PermissionOptionCard(
    title: String,
    description: String,
    accentColor: androidx.compose.ui.graphics.Color,
    icon: String,
    onClick: () -> Unit,
) {
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = NeuralSurfaceVariant.copy(alpha = 0.5f),
        ),
        border = CardDefaults.outlinedCardBorder().copy(
            width = 1.dp,
            brush = androidx.compose.ui.graphics.SolidColor(accentColor.copy(alpha = 0.3f)),
        ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = icon,
                style = MaterialTheme.typography.headlineMedium,
                color = accentColor,
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
    }
}
