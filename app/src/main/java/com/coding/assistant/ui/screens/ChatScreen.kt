package com.coding.assistant.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.AgentState
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.ChatViewModel
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.ContextProgressMeter
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.MessageBubble
import com.coding.assistant.ui.components.MessageInput
import com.coding.assistant.ui.components.SessionSheet
import com.coding.assistant.ui.components.ShellLogView
import com.coding.assistant.ui.components.StreamingBubble
import com.coding.assistant.ui.components.TaskPanel
import com.coding.assistant.ui.components.ThinkingCard
import com.coding.assistant.ui.components.UsageBar
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(app: MainApplication, onOpenModels: () -> Unit, modifier: Modifier = Modifier) {
    val agent = app.agent
    val model: ChatViewModel = viewModel()
    val state by agent.state.collectAsStateWithLifecycle()
    val messages by agent.messages.collectAsStateWithLifecycle()
    val memory by agent.taskMemory.collectAsStateWithLifecycle()
    val changed by agent.changedFiles.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    val log by app.shell.log.collectAsStateWithLifecycle()
    val live by app.shell.liveOutput.collectAsStateWithLifecycle()
    val entries = remember(log, state.sessionId) { log.filter { it.sessionId == state.sessionId } }
    var showShell by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.startRecording()
    }

    Column(modifier.fillMaxSize()) {
        ChatHeader(app, state, showShell, entries.size, onShowShell = { showShell = it })
        ThinkingCard(
            busy = state.busy,
            activity = state.runningCommand ?: state.currentTool,
            details = state.thinkingText,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        TaskPanel(memory, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Crossfade(showShell, Modifier.weight(1f), label = "view") { shell ->
            if (shell) {
                ShellLogView(
                    entries, state.runningCommand.takeIf { state.currentTool == "run_shell_command" }, live,
                    onClear = { app.shell.clearLog(state.sessionId) },
                )
            } else {
                MessageList(messages, state, list) { EmptyChat(app, engineState, onOpenModels) }
            }
        }
        val notice = model.error ?: state.notice
        AnimatedVisibility(visible = notice != null) {
            MessageBanner(
                notice.orEmpty(), color = ElectricBlue,
                onDismiss = { model.error = null; agent.dismissNotice() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        AnimatedVisibility(visible = changed.isNotEmpty() && !state.busy) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.files_changed, changed.size, changed.size),
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = agent::undoLastTurn) { Text(stringResource(R.string.undo)) }
            }
        }
        val present = engineState is LlamaEngine.EngineState.Ready || app.engine.isModelPresent()
        MessageInput(
            model = model,
            hint = stringResource(
                when {
                    !present -> R.string.chat_hint_no_model
                    state.busy -> R.string.chat_hint_busy
                    else -> R.string.chat_hint
                },
            ),
            enabled = present,
            busy = state.busy,
            onRecord = {
                val granted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO)
                if (granted == PackageManager.PERMISSION_GRANTED) model.startRecording()
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            },
            onStop = agent::cancelGeneration,
            onSent = {
                showShell = false
                scope.launch { list.scrollToItem(0) }
            },
        )
    }
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    state: AgentState,
    list: androidx.compose.foundation.lazy.LazyListState,
    empty: @Composable () -> Unit,
) {
    if (messages.isEmpty() && !state.busy) {
        empty()
        return
    }
    val scope = rememberCoroutineScope()
    val following by remember { derivedStateOf { list.firstVisibleItemIndex <= 1 } }
    val streaming = state.streamingText.isNotBlank()
    LaunchedEffect(messages.lastOrNull()?.id, streaming) {
        if (list.firstVisibleItemIndex <= 2) list.animateScrollToItem(0)
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Top),
        ) {
            if (streaming) item(key = "streaming") { StreamingBubble(state.streamingText) }
            items(messages.asReversed(), key = { it.id }) { MessageBubble(it, Modifier.animateItem()) }
        }
        AnimatedVisibility(
            visible = !following,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) {
            SmallFloatingActionButton(onClick = { scope.launch { list.animateScrollToItem(0) } }, containerColor = NeuralSurfaceVariant) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.scroll_to_latest), tint = MatrixGreen)
            }
        }
    }
}

@Composable
private fun EmptyChat(app: MainApplication, engineState: LlamaEngine.EngineState, onOpenModels: () -> Unit) {
    val workspace by app.workspaceManager.state.collectAsStateWithLifecycle()
    val present = app.engine.isModelPresent()
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        val title = when {
            engineState is LlamaEngine.EngineState.Error -> stringResource(R.string.chat_model_error, engineState.message)
            engineState is LlamaEngine.EngineState.Loading -> stringResource(R.string.chat_loading)
            !present -> stringResource(R.string.chat_no_model)
            else -> stringResource(R.string.chat_empty)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, color = TextPrimary, textAlign = TextAlign.Center)
        when {
            !present -> Button(onClick = onOpenModels) { Text(stringResource(R.string.get_model)) }
            engineState is LlamaEngine.EngineState.Error -> {
                Button(onClick = app::loadModel) { Text(stringResource(R.string.retry)) }
                TextButton(onClick = onOpenModels) { Text(stringResource(R.string.browse_models)) }
            }
            engineState is LlamaEngine.EngineState.Uninitialized ->
                Button(onClick = app::loadModel) { Text(stringResource(R.string.load_model)) }
            workspace.activeProject == null -> Text(
                stringResource(R.string.chat_empty_no_project), style = MaterialTheme.typography.bodyMedium,
                color = TextTertiary, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ChatHeader(app: MainApplication, state: AgentState, showShell: Boolean, shellCount: Int, onShowShell: (Boolean) -> Unit) {
    val usage by app.resourceMonitor.usage.collectAsStateWithLifecycle(ResourceMonitor.Usage())
    val perf by app.engine.perf.collectAsStateWithLifecycle()
    val sessions by app.agent.sessions.collectAsStateWithLifecycle(emptyList())
    var showSessions by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column {
        UsageBar(usage, app.engine.activeBackend == "NPU", perf.decodeTps)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = { showSessions = true }, color = NeuralSurface, shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            state.sessionName, style = MaterialTheme.typography.titleMedium, color = TextPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (state.linkedWorkspace.isNotBlank()) {
                            Text(state.linkedWorkspace, style = MaterialTheme.typography.labelSmall, color = MatrixGreen, maxLines = 1)
                        }
                    }
                    Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(R.string.sessions), tint = TextTertiary)
                }
            }
            TextButton(onClick = { onShowShell(!showShell) }) {
                Text(
                    when {
                        showShell -> stringResource(R.string.tab_chat)
                        shellCount > 0 -> stringResource(R.string.shell_count, shellCount)
                        else -> stringResource(R.string.shell)
                    },
                )
            }
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.menu), tint = TextSecondary)
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.compress_context)) },
                        enabled = !state.busy,
                        onClick = { showMenu = false; app.agent.compressNow() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clear_chat)) },
                        onClick = { showMenu = false; confirmClear = true },
                    )
                }
            }
        }
        ContextProgressMeter(
            state.contextUtilization, state.isCompressing, app.engine.contextTokens,
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }

    if (showSessions) SessionSheet(sessions, state.sessionId, app.agent, onDismiss = { showSessions = false })
    if (confirmClear) {
        ConfirmDialog(
            stringResource(R.string.clear_chat_confirm), stringResource(R.string.clear),
            onConfirm = {
                app.shell.clearLog(state.sessionId)
                app.agent.clearContext()
            },
            onDismiss = { confirmClear = false },
        )
    }
}
