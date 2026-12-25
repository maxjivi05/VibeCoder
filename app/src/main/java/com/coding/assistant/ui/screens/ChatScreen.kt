package com.coding.assistant.ui.screens

import com.coding.assistant.ui.components.CreateSheet
import com.coding.assistant.ui.components.MediaOffer
import com.coding.assistant.ui.components.TaskSheet
import com.coding.assistant.ui.components.ModelCategory
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.agent.TaskKind
import com.coding.assistant.agent.MediaKind
import java.io.File
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.AgentState
import com.coding.assistant.agent.DiffHunk
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.ChatViewModel
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.ChangesSheet
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.FileSheet
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.MessageBubble
import com.coding.assistant.ui.components.MessageInput
import com.coding.assistant.ui.components.SessionSheet
import com.coding.assistant.ui.components.ShellLogView
import com.coding.assistant.ui.components.StatusDot
import com.coding.assistant.ui.components.SkillSetCard
import com.coding.assistant.ui.components.StatusStrip
import com.coding.assistant.ui.components.StreamingBubble
import com.coding.assistant.ui.components.TaskPanel
import com.coding.assistant.ui.components.ThinkingCard
import com.coding.assistant.ui.components.fileSize
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.LineStrong
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.RaisedSurface
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(app: MainApplication, onOpenModels: (ModelCategory) -> Unit, onExit: () -> Unit, modifier: Modifier = Modifier) {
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
    var askForModel by remember { mutableStateOf(false) }
    var showTasks by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val made by app.media.progress.collectAsStateWithLifecycle()
    val skillSets by app.skillSets.entries.collectAsStateWithLifecycle()
    val offer by app.skillSets.offer.collectAsStateWithLifecycle()
    val shared by app.shared.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        shared?.let(model::take)
        app.shared.value = null
    }
    val needsModel = { kind: MediaKind -> app.media.choose(kind) == null }
    val getModel = { kind: MediaKind -> onOpenModels(ModelCategory.of(kind)) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    var changes by remember { mutableStateOf<List<DiffHunk>>(emptyList()) }
    var opened by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val micDenied = stringResource(R.string.microphone_denied)

    var wanted by rememberSaveable { mutableStateOf(ChatViewModel.Recording.DICTATION) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.startRecording(wanted) else model.error = micDenied
    }

    Column(modifier.fillMaxSize()) {
        ChatHeader(app, state, showShell, entries.size, onShowShell = { showShell = it }, onExit = onExit)
        ThinkingCard(
            busy = state.busy,
            activity = stringResource(activityOf(state.currentTool)),
            progress = made?.let {
                val name = listOfNotNull(it.name, it.processor).joinToString(" · ")
                if (it.steps > 0) stringResource(R.string.media_progress, name, it.step, it.steps) else name
            }
                ?: state.writing?.let { (file, lines) -> pluralStringResource(R.plurals.writing_lines, lines, file, lines) }.orEmpty(),
            details = state.thinkingText,
            compact = typing,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
        )
        if (!typing) TaskPanel(memory, { showTasks = true }, Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
        AnimatedContent(
            showShell, Modifier.weight(1f), label = "view",
            transitionSpec = {
                val direction = if (targetState) 1 else -1
                (fadeIn(Motion.standard()) + slideInHorizontally(Motion.standard()) { it / 10 * direction }) togetherWith fadeOut(Motion.quick())
            },
        ) { shell ->
            if (shell) {
                ShellLogView(
                    entries, state.runningCommand.takeIf { state.currentTool == "run_shell_command" }, live,
                    onClear = { app.shell.clearLog(state.sessionId) },
                )
            } else {
                MessageList(messages, state, list, agent.workspace.files::fileFor, onOpen = { opened = it to false }) {
                    EmptyChat(app, engineState, { onOpenModels(ModelCategory.CODING) }, onStarter = { model.draft = it })
                }
            }
        }
        val notice = model.error ?: state.notice
        AnimatedVisibility(visible = notice != null) {
            MessageBanner(
                notice.orEmpty(), color = Accent,
                onDismiss = { model.error = null; agent.dismissNotice() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
            )
        }
        val offered = skillSets.firstOrNull { it.set.id == offer }
        AnimatedVisibility(visible = offered != null) {
            if (offered != null) {
                SkillSetCard(
                    offered, app.skillSets, Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                    title = stringResource(if (offered.hasUpdate) R.string.skill_set_offer_update else R.string.skill_set_offer, offered.set.name),
                    onSkip = app.skillSets::decline,
                )
            }
        }
        AnimatedVisibility(visible = memory.openMedia.isNotEmpty() && !state.busy && !typing) {
            MediaOffer(app, memory.openMedia, getModel, Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
        }
        AnimatedVisibility(visible = changed.isNotEmpty() && !state.busy) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusDot(Good)
                Text(
                    pluralStringResource(R.plurals.files_changed, changed.size, changed.size),
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { scope.launch { changes = agent.changes() } }) { Text(stringResource(R.string.view)) }
                TextButton(onClick = agent::undoLastTurn) { Text(stringResource(R.string.undo)) }
            }
        }
        val loading = stringResource(R.string.chat_loading)
        val working = stringResource(R.string.media_wait)
        val creatingNow = state.busy && engineState !is LlamaEngine.EngineState.Ready
        MessageInput(
            model = model,
            hint = if (creatingNow) working else stringResource(if (state.busy) R.string.chat_hint_busy else R.string.chat_hint),
            busy = state.busy,
            effort = settings.effort,
            onEffort = { effort -> app.settings.update { it.copy(effort = effort) } },
            onTasks = { showTasks = true },
            kinds = app.media.kinds,
            onCreate = { creating = true },
            onRecord = { kind ->
                wanted = kind
                val granted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO)
                if (granted == PackageManager.PERMISSION_GRANTED) model.startRecording(kind)
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            },
            onStop = agent::cancelGeneration,
            onSend = {
                when (engineState) {
                    is LlamaEngine.EngineState.Ready -> {
                        model.send()
                        showShell = false
                        scope.launch { list.scrollToItem(0) }
                    }
                    is LlamaEngine.EngineState.Loading -> model.error = loading
                    else -> if (creatingNow) model.error = working else askForModel = true
                }
            },
        )
    }
    if (changes.isNotEmpty()) ChangesSheet(changes, onOpen = { path, folder -> opened = path to folder }) { changes = emptyList() }
    opened?.let { (path, folder) -> FileSheet(agent.workspace.files, path, folder) { opened = null } }
    if (showTasks) {
        val startTasks = stringResource(R.string.tasks_start_prompt)
        TaskSheet(
            memory, state.busy, memory.checks(settings.effort.reviews > 0),
            onAdd = { text -> agent.changeTasks { it.with(TaskStep(text, kind = TaskKind.USER)) } },
            onAddCheck = agent::addCheck,
            onRemove = { step -> agent.changeTasks { it.without(step) } },
            needsModel = { app.media.choose(it) == null }, onGetModel = { showTasks = false; getModel(it) },
            onStart = {
                when {
                    memory.agentSteps.none { it.open } -> agent.finishMedia(startTasks)
                    engineState is LlamaEngine.EngineState.Ready -> agent.processUserMessage(startTasks)
                    else -> askForModel = true
                }
            },
            onDismiss = { showTasks = false },
        )
    }
    if (creating) {
        CreateSheet(
            app.media.kinds, { app.media.recommended(it).takeIf { _ -> needsModel(it) } }, needsModel, getModel, app.media::bytesLeft,
            onCreate = { agent.createNow(it, it.prompt) },
            onDownload = { request, chosen ->
                agent.waitForModels()
                agent.addMedia(request)
                app.media.download(chosen)
            },
            onDismiss = { creating = false },
        )
    }
    if (model.speechPrompt != null) {
        ConfirmDialog(
            stringResource(R.string.speech_prompt, fileSize(settings.speechModel.bytes)), stringResource(R.string.model_download),
            onConfirm = { model.answerSpeechPrompt(true) }, onDismiss = { model.answerSpeechPrompt(false) }, color = Accent,
        )
    }
    if (askForModel) {
        ConfirmDialog(
            stringResource(R.string.load_model_first), stringResource(R.string.choose_model),
            onConfirm = { onOpenModels(ModelCategory.CODING) }, onDismiss = { askForModel = false }, color = Accent,
        )
    }
}

private const val STREAMING = "streaming"

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    state: AgentState,
    list: androidx.compose.foundation.lazy.LazyListState,
    fileOf: (String) -> File?,
    onOpen: (String) -> Unit,
    empty: @Composable () -> Unit,
) {
    if (messages.isEmpty() && !state.busy) {
        empty()
        return
    }
    val scope = rememberCoroutineScope()
    val near = with(LocalDensity.current) { 72.dp.roundToPx() }
    val following by remember(near) { derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= near } }
    val streaming = state.streamingText.isNotBlank()
    LaunchedEffect(messages.lastOrNull()?.id, streaming) {
        if (list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset <= near) list.animateScrollToItem(0)
    }
    LaunchedEffect(streaming) {
        var height = 0
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == STREAMING }?.size ?: 0 }.collect { size ->
            if (height in 1 until size && !following) list.dispatchRawDelta((size - height).toFloat())
            height = size
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            reverseLayout = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Top),
        ) {
            if (streaming) item(key = STREAMING) { StreamingBubble(state.streamingText) }
            items(messages.asReversed(), key = { it.id }) { MessageBubble(it, fileOf, onOpen, Modifier.animateItem()) }
        }
        AnimatedVisibility(
            visible = !following,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) {
            SmallFloatingActionButton(onClick = { scope.launch { list.animateScrollToItem(0) } }, containerColor = RaisedSurface, shape = CircleShape) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.scroll_to_latest), tint = Accent)
            }
        }
    }
}

private fun activityOf(tool: String?): Int = when (tool) {
    "read_file" -> R.string.tool_read
    "search_workspace" -> R.string.tool_search
    "write_file", "edit_workspace_file" -> R.string.tool_edit
    "run_shell_command" -> R.string.tool_shell
    "update_plan" -> R.string.tool_plan
    "git" -> R.string.tool_git
    "github" -> R.string.tool_github
    "clone_github_repository" -> R.string.tool_clone
    "use_skill" -> R.string.tool_skill
    "quality_check" -> R.string.tool_check
    "create_media" -> R.string.tool_media
    "execute_web_research" -> R.string.tool_web
    "use_connector" -> R.string.tool_connector
    else -> R.string.thinking
}

@Composable
private fun EmptyChat(app: MainApplication, engineState: LlamaEngine.EngineState, onOpenModels: () -> Unit, onStarter: (String) -> Unit) {
    val workspace by app.workspaceManager.state.collectAsStateWithLifecycle()
    val selected by app.modelManager.selectedModel.collectAsStateWithLifecycle()
    val download by ModelDownloadService.state.collectAsStateWithLifecycle()
    val ready = remember(selected, download.active, engineState) { app.modelManager.loadable() }
    val present = ready != null
    val load = { if (ready != null) app.useModel(ready) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        if (LocalConfiguration.current.screenHeightDp >= 560) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(128.dp))
        }
        val title = when {
            engineState is LlamaEngine.EngineState.Error -> stringResource(R.string.chat_model_error, engineState.message)
            engineState is LlamaEngine.EngineState.Loading -> stringResource(R.string.chat_loading)
            !present -> stringResource(R.string.chat_no_model)
            engineState is LlamaEngine.EngineState.Uninitialized -> stringResource(R.string.chat_not_loaded)
            else -> stringResource(R.string.chat_empty)
        }
        val failed = engineState is LlamaEngine.EngineState.Error
        Text(
            title, style = if (failed) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium,
            color = TextPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 8.dp),
        )
        val action = Modifier.widthIn(max = 320.dp).fillMaxWidth()
        when {
            !present -> AppButton(stringResource(R.string.get_model), onOpenModels, action, icon = Icons.Default.Download)
            failed -> {
                AppButton(stringResource(R.string.retry), load, action)
                AppButton(stringResource(R.string.browse_models), onOpenModels, action, primary = false)
            }
            engineState is LlamaEngine.EngineState.Uninitialized -> {
                AppButton(stringResource(R.string.load_named, ready?.name.orEmpty()), load, action)
                AppButton(stringResource(R.string.choose_model), onOpenModels, action, primary = false)
            }
            else -> {
                val starters = if (workspace.activeProject != null) listOf(R.string.starter_explain, R.string.starter_bug, R.string.starter_tests)
                else listOf(R.string.starter_app, R.string.starter_research)
                starters.forEach { id ->
                    val text = stringResource(id)
                    AppCard(Modifier.widthIn(max = 420.dp), onClick = { onStarter(text) }) {
                        Text(text, style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatHeader(app: MainApplication, state: AgentState, showShell: Boolean, shellCount: Int, onShowShell: (Boolean) -> Unit, onExit: () -> Unit) {
    val usage by app.resourceMonitor.usage.collectAsStateWithLifecycle(ResourceMonitor.Usage())
    val perf by app.engine.perf.collectAsStateWithLifecycle()
    val sessions by app.agent.sessions.collectAsStateWithLifecycle(emptyList())
    val selected by app.modelManager.selectedModel.collectAsStateWithLifecycle()
    val engineState by app.engine.state.collectAsStateWithLifecycle()
    var showSessions by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.padding(start = 16.dp, end = 14.dp, top = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.weight(1f).clip(ControlShape).clickable(role = Role.Button) { showSessions = true }.padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        state.sessionName, style = MaterialTheme.typography.titleLarge, color = TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusDot(
                            when (engineState) {
                                is LlamaEngine.EngineState.Ready -> Good
                                is LlamaEngine.EngineState.Loading -> Warning
                                is LlamaEngine.EngineState.Error -> Danger
                                else -> TextTertiary
                            },
                        )
                        Text(
                            listOf(
                                state.linkedWorkspace,
                                if (engineState is LlamaEngine.EngineState.Uninitialized) stringResource(R.string.chat_not_loaded)
                                else (app.modelManager.modelFor(app.engine.currentModelPath) ?: selected).name,
                            ).filter { it.isNotBlank() }.joinToString("  ·  "),
                            style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(R.string.sessions), tint = TextTertiary)
            }
            val shellLabel = if (shellCount > 0) stringResource(R.string.shell_count, shellCount) else stringResource(R.string.shell)
            IconTile(
                if (showShell) Icons.AutoMirrored.Filled.Chat else Icons.Default.Terminal,
                if (showShell) stringResource(R.string.tab_chat) else shellLabel, { onShowShell(!showShell) }, active = showShell,
            )
            Box {
                IconTile(Icons.Default.MoreVert, stringResource(R.string.menu), { showMenu = true })
                DropdownMenu(
                    expanded = showMenu, onDismissRequest = { showMenu = false }, shape = ControlShape, border = BorderStroke(1.dp, LineStrong),
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.new_session)) },
                        onClick = { showMenu = false; app.taskGuard.run(app.agent::startNewSession) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.compress_context)) },
                        enabled = !state.busy,
                        onClick = { showMenu = false; app.agent.compressNow() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clear_chat), color = Danger) },
                        onClick = { showMenu = false; confirmClear = true },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.exit)) },
                        onClick = { showMenu = false; onExit() },
                    )
                }
            }
        }
        StatusStrip(
            state.contextUtilization, state.isCompressing, if (app.engine.knowsContext) app.engine.contextTokens else 0, usage,
            app.engine.activeBackend != "CPU", perf.decodeTps,
        )
    }

    if (showSessions) SessionSheet(sessions, state.sessionId, app.agent, app.taskGuard, onDismiss = { showSessions = false })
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
