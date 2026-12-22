package com.coding.assistant.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.rememberStorageRequest
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.AppBackground
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(app: MainApplication) {
    val status by app.permissionManager.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }

    fun finish() = app.settings.update { it.copy(onboarded = true) }
    fun onResult(granted: Boolean) = if (granted) finish() else failed = true
    val request = rememberStorageRequest(app.permissionManager, ::onResult)

    Surface(color = AppBackground, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(168.dp))
            Text(
                stringResource(R.string.onboarding_title), style = MaterialTheme.typography.headlineMedium,
                color = TextPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 8.dp),
            )
            Choice(R.string.onboarding_all, R.string.onboarding_all_help, Icons.Default.Storage, selected = true) {
                if (status.storageGranted) finish() else request()
            }
            if (status.canAutoGrant) {
                Choice(R.string.onboarding_auto, null, Icons.Default.Bolt) { scope.launch { onResult(app.permissionManager.autoGrant()) } }
            }
            Choice(R.string.onboarding_app, R.string.onboarding_app_help, Icons.Default.Folder, onClick = ::finish)
            if (failed) MessageBanner(stringResource(R.string.grant_failed), onDismiss = { failed = false })
        }
    }
}

@Composable
private fun Choice(title: Int, help: Int?, icon: ImageVector, selected: Boolean = false, onClick: () -> Unit) {
    AppCard(Modifier.widthIn(max = 520.dp), selected = selected, onClick = onClick) {
        Row(
            Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) Accent else TextSecondary, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                if (help != null) Text(stringResource(help), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
    }
}
