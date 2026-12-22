package com.coding.assistant.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.ui.components.ApprovalSheet
import com.coding.assistant.ui.screens.ChatScreen
import com.coding.assistant.ui.screens.ConnectorsScreen
import com.coding.assistant.ui.screens.ModelPickerScreen
import com.coding.assistant.ui.screens.OnboardingScreen
import com.coding.assistant.ui.screens.SettingsScreen
import com.coding.assistant.ui.screens.WorkspaceScreen
import com.coding.assistant.ui.theme.NeuralBackground
import com.coding.assistant.ui.theme.NeuralSurface

private enum class Route { CHAT, WORKSPACE, SETTINGS, MODELS, CONNECTORS }

private data class Tab(val route: Route, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(Route.CHAT, R.string.tab_chat, Icons.AutoMirrored.Filled.Chat),
    Tab(Route.WORKSPACE, R.string.tab_workspace, Icons.Default.Folder),
    Tab(Route.SETTINGS, R.string.tab_settings, Icons.Default.Settings),
)

@Composable
fun AppNavigation(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    AnimatedContent(settings.onboarded, label = "root", transitionSpec = { fadeIn() togetherWith fadeOut() }) { onboarded ->
        if (onboarded) MainScaffold(app) else OnboardingScreen(app)
    }
}

@Composable
private fun MainScaffold(app: MainApplication) {
    var route by rememberSaveable { mutableStateOf(Route.CHAT) }
    val holder = rememberSaveableStateHolder()
    val agentState by app.agent.state.collectAsStateWithLifecycle()
    val isTab = tabs.any { it.route == route }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(agentState.busy) {
        if (agentState.busy && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            app.settings.claimNotificationPrompt()
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    BackHandler(enabled = route != Route.CHAT) { route = if (isTab) Route.CHAT else Route.SETTINGS }

    Scaffold(
        containerColor = NeuralBackground,
        bottomBar = {
            AnimatedVisibility(isTab, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                NavigationBar(containerColor = NeuralSurface) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = { route = tab.route },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.label)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            AnimatedContent(
                targetState = route,
                label = "route",
                transitionSpec = {
                    val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(260)) { it / 6 * direction } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(260)) { -it / 6 * direction } + fadeOut(tween(120)))
                },
            ) { target ->
                holder.SaveableStateProvider(target) {
                    when (target) {
                        Route.CHAT -> ChatScreen(app, onOpenModels = { route = Route.MODELS })
                        Route.WORKSPACE -> WorkspaceScreen(app, onOpened = { route = Route.CHAT })
                        Route.SETTINGS -> SettingsScreen(
                            app, onOpenModels = { route = Route.MODELS }, onOpenConnectors = { route = Route.CONNECTORS },
                        )
                        Route.MODELS -> ModelPickerScreen(app, onBack = { route = Route.SETTINGS })
                        Route.CONNECTORS -> ConnectorsScreen(app.connectors, onBack = { route = Route.SETTINGS })
                    }
                }
            }
        }
    }
    ApprovalSheet(agentState.pendingApproval, app.agent::answerApproval)
}
