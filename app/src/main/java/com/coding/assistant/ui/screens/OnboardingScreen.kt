package com.coding.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.rememberStorageRequest
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralBackground
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.TerminalAmber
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

    Surface(color = NeuralBackground, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text("</>", style = MaterialTheme.typography.displayLarge, color = MatrixGreen)
            Text(
                stringResource(R.string.onboarding_title), style = MaterialTheme.typography.headlineMedium,
                color = TextPrimary, textAlign = TextAlign.Center,
            )
            Choice(R.string.onboarding_all, R.string.onboarding_all_help, MatrixGreen) {
                if (status.storageGranted) finish() else request()
            }
            if (status.canAutoGrant) {
                Choice(R.string.onboarding_auto, null, ElectricBlue) { scope.launch { onResult(app.permissionManager.autoGrant()) } }
            }
            Choice(R.string.onboarding_app, R.string.onboarding_app_help, TerminalAmber, ::finish)
            if (failed) MessageBanner(stringResource(R.string.grant_failed), onDismiss = { failed = false })
        }
    }
}

@Composable
private fun Choice(title: Int, help: Int?, accent: Color, onClick: () -> Unit) {
    Surface(onClick = onClick, color = NeuralSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = accent)
            if (help != null) Text(stringResource(help), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
    }
}
