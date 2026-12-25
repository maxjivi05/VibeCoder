package com.coding.assistant.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.components.ApprovalSheet
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.ModelCategory
import com.coding.assistant.ui.screens.ChatScreen
import com.coding.assistant.ui.screens.ConnectorsScreen
import com.coding.assistant.ui.screens.ModelPickerScreen
import com.coding.assistant.ui.screens.OnboardingScreen
import com.coding.assistant.ui.screens.ScheduleScreen
import com.coding.assistant.ui.screens.SettingsScreen
import com.coding.assistant.ui.screens.SkillsScreen
import com.coding.assistant.ui.screens.WorkspaceScreen
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.AppBackground
import com.coding.assistant.ui.theme.CardShape
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextSecondary

private enum class Route {
    CHAT, WORKSPACE, SCHEDULE, SKILLS, SETTINGS, MODELS, CONNECTORS;

    val tab: Route get() = if (this == MODELS || this == CONNECTORS) SETTINGS else this
}

private data class Tab(val route: Route, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(Route.CHAT, R.string.tab_chat, Icons.AutoMirrored.Filled.Chat),
    Tab(Route.WORKSPACE, R.string.tab_workspace, Icons.Default.Folder),
    Tab(Route.SCHEDULE, R.string.tab_schedule, Icons.Default.Schedule),
    Tab(Route.SKILLS, R.string.tab_skills, Icons.Default.AutoAwesome),
    Tab(Route.SETTINGS, R.string.tab_settings, Icons.Default.Settings),
)

@Composable
fun AppNavigation(app: MainApplication) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    AnimatedContent(settings.onboarded, label = "root", transitionSpec = { fadeIn(Motion.standard()) togetherWith fadeOut(Motion.quick()) }) { onboarded ->
        if (onboarded) MainScaffold(app) else OnboardingScreen(app)
    }
}

@Composable
private fun MainScaffold(app: MainApplication) {
    var route by rememberSaveable { mutableStateOf(Route.CHAT) }
    var modelsFrom by rememberSaveable { mutableStateOf(Route.SETTINGS) }
    val agentState by app.agent.state.collectAsStateWithLifecycle()
    val isTab = tabs.any { it.route == route }
    val shared by app.shared.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null) route = Route.CHAT }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(agentState.busy) {
        if (agentState.busy && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            app.settings.claimNotificationPrompt()
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    var confirmExit by rememberSaveable { mutableStateOf(false) }
    BackHandler {
        when {
            route == Route.CHAT -> confirmExit = true
            isTab -> route = Route.CHAT
            else -> route = if (route == Route.MODELS) modelsFrom else Route.SETTINGS
        }
    }

    val select = { next: Route ->
        if (next == Route.MODELS) modelsFrom = route
        route = next
    }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    BoxWithConstraints(Modifier.fillMaxSize().background(AppBackground).drawBehind { drawGlow() }) {
        val wide = maxWidth >= 600.dp
        val bars = WindowInsets.safeDrawing
        if (wide) {
            Row(Modifier.fillMaxSize().windowInsetsPadding(bars)) {
                NavRail(route, select)
                VerticalDivider(color = Line)
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 840.dp)) { Screens(app, route, modelsFrom, select) { confirmExit = true } }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().windowInsetsPadding(bars)) {
                Box(Modifier.weight(1f)) { Screens(app, route, modelsFrom, select) { confirmExit = true } }
                AnimatedVisibility(
                    isTab && !typing,
                    enter = expandVertically(Motion.standard()) + fadeIn(Motion.standard()),
                    exit = shrinkVertically(Motion.standard()) + fadeOut(Motion.quick()),
                ) { NavBar(route, select) }
            }
        }
    }
    ApprovalSheet(agentState.pendingApproval, app.agent::answerApproval)
    val pending by app.taskGuard.pending.collectAsStateWithLifecycle()
    pending?.let { action ->
        ConfirmDialog(
            stringResource(R.string.stop_task_confirm), stringResource(R.string.stop),
            onConfirm = { app.taskGuard.stopThen(action) }, onDismiss = app.taskGuard::dismiss,
        )
    }
    if (confirmExit) {
        val download by ModelDownloadService.state.collectAsStateWithLifecycle()
        val message = when {
            agentState.busy -> R.string.exit_confirm_task
            download.active -> R.string.exit_confirm_download
            else -> R.string.exit_confirm
        }
        ConfirmDialog(
            stringResource(message), stringResource(R.string.exit), onConfirm = app.exit::run, onDismiss = { confirmExit = false },
        )
    }
}

private fun DrawScope.drawGlow() {
    val radius = size.maxDimension * 0.55f
    drawRect(Brush.radialGradient(listOf(Accent.copy(alpha = 0.09f), Color.Transparent), Offset.Zero, radius))
}

@Composable
private fun Screens(app: MainApplication, route: Route, modelsFrom: Route, onRoute: (Route) -> Unit, onExit: () -> Unit) {
    val holder = rememberSaveableStateHolder()
    var category by rememberSaveable { mutableStateOf(ModelCategory.CODING) }
    AnimatedContent(
        targetState = route,
        label = "route",
        transitionSpec = {
            val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
            (slideInHorizontally(Motion.standard()) { it / 8 * direction } + fadeIn(Motion.standard())) togetherWith
                (slideOutHorizontally(Motion.standard()) { -it / 8 * direction } + fadeOut(Motion.quick()))
        },
    ) { target ->
        holder.SaveableStateProvider(target) {
            when (target) {
                Route.CHAT -> ChatScreen(app, onOpenModels = { category = it; onRoute(Route.MODELS) }, onExit = onExit)
                Route.WORKSPACE -> WorkspaceScreen(app, onOpened = { onRoute(Route.CHAT) })
                Route.SCHEDULE -> ScheduleScreen(app, onOpenChat = { onRoute(Route.CHAT) })
                Route.SKILLS -> SkillsScreen(app)
                Route.SETTINGS -> SettingsScreen(
                    app, onOpenModels = { category = ModelCategory.CODING; onRoute(Route.MODELS) }, onOpenConnectors = { onRoute(Route.CONNECTORS) },
                )
                Route.MODELS -> ModelPickerScreen(
                    app, category, { category = it }, onBack = { onRoute(modelsFrom) }, onChosen = { if (modelsFrom == Route.CHAT) onRoute(Route.CHAT) },
                )
                Route.CONNECTORS -> ConnectorsScreen(app, onBack = { onRoute(Route.SETTINGS) })
            }
        }
    }
}

@Composable
private fun NavBar(route: Route, onRoute: (Route) -> Unit) {
    Column {
        HorizontalDivider(color = Line)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) { tabs.forEach { NavItem(it, route == it.route, Modifier.weight(1f)) { onRoute(it.route) } } }
    }
}

@Composable
private fun NavRail(route: Route, onRoute: (Route) -> Unit) {
    Column(
        Modifier.width(104.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp).selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(72.dp))
        tabs.forEach { NavItem(it, route.tab == it.route, Modifier.fillMaxWidth()) { onRoute(it.route) } }
    }
}

@Composable
private fun NavItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Accent.copy(alpha = 0.16f) else Color.Transparent, Motion.standard(), label = "fill")
    val ink by animateColorAsState(if (selected) Accent else TextSecondary, Motion.standard(), label = "ink")
    val lift by animateFloatAsState(if (selected) 1.08f else 1f, Motion.settle(), label = "lift")
    Column(
        modifier.clip(CardShape).background(fill).selectable(selected, role = Role.Tab, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            tab.icon, contentDescription = null, tint = ink,
            modifier = Modifier.size(24.dp).graphicsLayer { scaleX = lift; scaleY = lift },
        )
        Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
    }
}
