package com.coding.assistant.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.coding.assistant.ui.StagedAttachment
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.components.*
import com.coding.assistant.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    messages: List<ChatMessage>,
    isThinking: Boolean,
    currentTool: String?,
    contextUtilization: Float,
    contextWindow: Int = 4096,
    decodeTps: Float = 0f,
    isCompressing: Boolean,
    streamingText: String,
    isStreaming: Boolean,
    runningCommand: String? = null,
    thinkingText: String = "",
    engineReady: Boolean = false,
    engineLoading: Boolean = false,
    /** Why the engine failed to load, when it did. Surfaced instead of a dead input box. */
    engineError: String? = null,
    /** Whether the selected model's file is actually on disk. */
    modelDownloaded: Boolean = false,
    sessionName: String = "New Session",
    linkedWorkspace: String = "",
    savedWorkspaces: List<String> = emptyList(),
    shellLog: List<SimpleShell.ShellLogEntry> = emptyList(),
    usage: ResourceMonitor.Usage = ResourceMonitor.Usage(),
    sessions: List<com.coding.assistant.db.SessionEntity> = emptyList(),
    currentSessionId: String = "",
    onClearShell: () -> Unit = {},
    onSendMessage: (String) -> Unit,
    onVoiceInput: () -> Unit,
    onStopGeneration: () -> Unit = {},
    onClearContext: () -> Unit = {},
    onCompressContext: () -> Unit = {},
    onRenameSession: (String) -> Unit = {},
    onCloseSession: () -> Unit = {},
    onSetWorkspace: (String) -> Unit = {},
    onNewSession: () -> Unit = {},
    onSwitchSession: (String) -> Unit = {},
    onRenameSessionId: (String, String) -> Unit = { _, _ -> },
    onCloseSessionId: (String) -> Unit = {},
    onImportFile: (Uri) -> Unit = {},
    onImportPhoto: (Uri) -> Unit = {},
    onImportAudio: (Uri) -> Unit = {},
    // Staged attachments: shown as chips above the input, sent with the next message.
    pendingAttachments: List<com.coding.assistant.ui.StagedAttachment> = emptyList(),
    onRemoveAttachment: (Int) -> Unit = {},
    isRecording: Boolean = false,
    onStartRecording: () -> Unit = {},
    onStopRecording: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    var showSessionDialog by remember { mutableStateOf(false) }
    var showShell by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }

    // Back within the Chat tab: close the session dialog / leave the Shell view first,
    // taking priority over the app-level back handler while either is open.
    androidx.activity.compose.BackHandler(enabled = showSessionDialog || showShell) {
        when {
            showSessionDialog -> showSessionDialog = false
            showShell -> showShell = false
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(onImportPhoto)
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(onImportAudio)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(onImportFile)
    }

    // "At bottom" iff there is nothing more to scroll into view below. This is robust
    // even for a streaming message taller than the screen (unlike offset math).
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    // Stick-to-bottom intent: only keep pinned when the user is actually at the bottom.
    // Re-evaluated when a scroll settles — programmatic scrolls end at the bottom (stays
    // pinned); a user scroll-up ends above it (unpins) until they scroll back down.
    var autoScroll by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { inProgress -> if (!inProgress) autoScroll = !listState.canScrollForward }
    }

    // Scroll fully to the end, revealing the bottom of a taller-than-screen last item.
    suspend fun scrollToEnd() {
        val lastIdx = listState.layoutInfo.totalItemsCount - 1
        if (lastIdx < 0) return
        listState.scrollToItem(lastIdx)
        var guard = 0
        while (listState.canScrollForward && guard < 16) {
            listState.scrollBy(4000f)
            guard++
        }
    }

    // New message (incl. tall orange tool results) → pin to bottom if we were at bottom.
    LaunchedEffect(messages.size) {
        if (autoScroll && messages.isNotEmpty()) scrollToEnd()
    }
    // Keep the bottom pinned as the streaming text (or tool output) grows.
    LaunchedEffect(streamingText, isStreaming) {
        if (autoScroll) scrollToEnd()
    }
    LaunchedEffect(isStreaming) {
        while (isStreaming) {
            if (autoScroll) scrollToEnd()
            kotlinx.coroutines.delay(60)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column(modifier = Modifier.statusBarsPadding()) {
                // NPU / CPU / GPU usage strip — very top, compact.
                UsageBar(usage = usage)

                // Clear (left) · VibeCoder (center) · Compress (right) — directly under the
                // monitors, almost touching, all on one row at the same height.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        TextButton(
                            onClick = onClearContext,
                            colors = ButtonDefaults.textButtonColors(contentColor = TextTertiary),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            text = "VibeCoder",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                        )
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        TextButton(
                            onClick = onCompressContext,
                            colors = ButtonDefaults.textButtonColors(contentColor = TextTertiary),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Compress", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // Chat / Shell / Session control — tab between the conversation and the
                // live shell, or open the session switcher to swap project/session.
                ChatShellSessionToggle(
                    showShell = showShell,
                    shellCount = shellLog.size,
                    onChat = { showShell = false },
                    onShell = { showShell = true },
                    onSession = { showSessionDialog = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )

                ContextProgressMeter(
                    utilization = contextUtilization,
                    contextWindow = contextWindow,
                    decodeTps = decodeTps,
                    isCompressing = isCompressing,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                HorizontalDivider(color = GridLine, thickness = 0.5.dp)
            }
        },
        bottomBar = {
            Surface(
                color = NeuralSurface,
                tonalElevation = 4.dp,
                // Sit directly on top of the keyboard (no black gap) when open, and just
                // above the bottom nav bar when closed. The nav bar = the 80dp Material
                // NavigationBar + the system gesture inset; pad by whichever is taller.
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime.union(
                        WindowInsets.navigationBars.add(WindowInsets(bottom = 80.dp))
                    )
                ),
            ) {
                Column {
                    // Staged attachments (chips) — shown above the input until sent.
                    if (pendingAttachments.isNotEmpty() || isRecording) {
                        AttachmentStrip(
                            attachments = pendingAttachments,
                            isRecording = isRecording,
                            onRemove = onRemoveAttachment,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            FilledIconButton(
                                // While recording, the + becomes a Stop button; tapping it
                                // ends the recording and stages the clip as an attachment.
                                onClick = {
                                    if (isRecording) onStopRecording() else showAttachMenu = true
                                },
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (isRecording) PulsingRed else NeuralSurfaceVariant,
                                    contentColor = if (isRecording) NeuralBackground else MatrixGreen,
                                ),
                            ) {
                                Icon(
                                    imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Add,
                                    contentDescription = if (isRecording) "Stop recording" else "Attach",
                                )
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Record Audio") },
                                    leadingIcon = { Icon(Icons.Default.Mic, contentDescription = null) },
                                    onClick = { showAttachMenu = false; onStartRecording() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import Audio") },
                                    leadingIcon = { Icon(Icons.Default.AudioFile, contentDescription = null) },
                                    onClick = { showAttachMenu = false; audioPicker.launch("audio/*") },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import Photo") },
                                    leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        photoPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import File") },
                                    leadingIcon = { Icon(Icons.Default.AttachFile, contentDescription = null) },
                                    onClick = { showAttachMenu = false; filePicker.launch("*/*") },
                                )
                            }
                        }

                        Spacer(Modifier.width(4.dp))

                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    text = when {
                                        engineError != null -> "Model unavailable — see Settings"
                                        engineLoading -> "Model is loading..."
                                        !modelDownloaded -> "Download a model in Settings first"
                                        !engineReady -> "Model not loaded — see Settings"
                                        isThinking -> "Type — will send after current generation"
                                        else -> "Type your coding prompt..."
                                    },
                                    color = TextTertiary,
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MatrixGreen.copy(alpha = 0.5f),
                                unfocusedBorderColor = CardBorder,
                                focusedContainerColor = NeuralSurfaceVariant,
                                unfocusedContainerColor = NeuralSurfaceVariant,
                                cursorColor = MatrixGreen,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            enabled = engineReady,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (inputText.isNotBlank() || pendingAttachments.isNotEmpty()) {
                                        val text = inputText.trim()
                                        inputText = ""
                                        if (isThinking || isStreaming) {
                                            onStopGeneration()
                                        }
                                        onSendMessage(text)
                                    }
                                }
                            ),
                            singleLine = true,
                        )

                        Spacer(Modifier.width(4.dp))

                        val canSend = inputText.isNotBlank() || pendingAttachments.isNotEmpty()
                        // Show Stop (red X) only while generating with nothing queued to send.
                        val showStop = (isThinking || isStreaming) && !canSend
                        FilledIconButton(
                            onClick = {
                                if (showStop) {
                                    onStopGeneration()
                                } else if (canSend) {
                                    val text = inputText.trim()
                                    inputText = ""
                                    if (isThinking || isStreaming) {
                                        onStopGeneration()
                                    }
                                    onSendMessage(text)
                                }
                            },
                            enabled = engineReady && (showStop || canSend),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (showStop) PulsingRed else MatrixGreen,
                                contentColor = NeuralBackground,
                                disabledContainerColor = NeuralSurfaceVariant,
                            ),
                        ) {
                            Icon(
                                imageVector = if (showStop) Icons.Default.Close else Icons.Default.Send,
                                contentDescription = if (showStop) "Stop" else "Send",
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            // Split the live stream: an intermediate tool-call round is "thinking" (its
            // reasoning belongs in the collapsible card), whereas the model's final answer
            // should type out live in a chat bubble. A tool round is identified by a call
            // marker appearing in the stream.
            val streamHasToolCall = streamingText.let { s ->
                s.contains("{\"function") || s.contains("\"function\"") ||
                    s.contains("<|tool_call") || s.contains("<tool_call") || s.contains("function_call")
            }
            // The final answer as it streams in — shown as a live typewriter bubble below.
            // Kept visible even after streaming stops (until the committed message replaces
            // it) so the bubble never blinks away when typing finishes.
            val streamingAnswer = if (!streamHasToolCall) streamingText.trim() else ""

            // Thinking indicator card — collapsed by default; expand (▼) to see the model's
            // live reasoning + tool activity. The final answer is NOT shown here (it types
            // into a chat bubble instead), so the user's thoughts stay out of the chat.
            val liveThinking = buildString {
                if (thinkingText.isNotEmpty()) append(thinkingText)
                if (streamingText.isNotEmpty() && streamHasToolCall) {
                    if (isNotEmpty()) append("\n")
                    append(streamingText)
                }
            }
            ThinkingCard(
                isThinking = isThinking || isStreaming,
                currentTool = currentTool,
                thinkingText = liveThinking,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            // Model loading banner
            if (engineLoading) {
                Surface(
                    color = NeuralSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MatrixGreen,
                        )
                        Text(
                            "Loading model...",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }
            }

            if (showShell) {
                // Shell view — live terminal of everything the session's shell ran.
                ShellLogView(
                    entries = shellLog,
                    onClear = onClearShell,
                    modifier = Modifier.weight(1f),
                )
            } else {
                // Message list
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    if (messages.isEmpty() && !engineLoading) {
                        item {
                            // Report the engine's ACTUAL state. This used to say "Model ready"
                            // whenever the engine simply wasn't loading — so a fresh install
                            // with no model, and a model that failed to load, both claimed
                            // readiness next to a disabled input box and no explanation.
                            Text(
                                text = when {
                                    engineError != null ->
                                        "⚠️ The model couldn't be loaded.\n$engineError\n\n" +
                                            "Open Settings to load it again or choose another model."
                                    engineReady -> "Model ready — start coding!"
                                    !modelDownloaded ->
                                        "No model downloaded yet.\n\n" +
                                            "Open Settings → Browse models to download one, " +
                                            "then it loads automatically on the next launch."
                                    else -> "Model downloaded but not loaded.\nOpen Settings and tap Load model."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (engineError != null) ContextRed else TextTertiary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 24.dp, horizontal = 16.dp).fillMaxWidth(),
                            )
                        }
                    }

                    items(
                        items = messages,
                        key = { "${it.role}_${it.content.take(40)}_${it.hashCode()}" },
                    ) { message ->
                        MessageBubble(message)
                    }
                    // The model's final answer types out live here (typewriter) and STAYS on
                    // screen — the committed message replaces this bubble seamlessly.
                    if (streamingAnswer.isNotEmpty()) {
                        item(key = "streaming_answer") { StreamingBubble(streamingAnswer) }
                    }
                    // Live "executing command" chip — shown while a tool/command runs. Tap it
                    // to jump to the Shell tab and watch that command's output stream.
                    if (runningCommand != null) {
                        item(key = "running_command") {
                            RunningCommandChip(
                                command = runningCommand,
                                onClick = { showShell = true },
                            )
                        }
                    }
                }
            }
        }
    }

    // Session switcher dialog — new / switch / rename / close.
    if (showSessionDialog) {
        SessionSwitcherDialog(
            sessions = sessions,
            currentSessionId = currentSessionId,
            onDismiss = { showSessionDialog = false },
            onNewSession = { onNewSession(); showSessionDialog = false },
            onSwitchSession = { onSwitchSession(it); showSessionDialog = false },
            onRenameSession = { id, name -> onRenameSessionId(id, name) },
            onCloseSession = { onCloseSessionId(it) },
        )
    }
}

@Composable
private fun SessionSwitcherDialog(
    sessions: List<com.coding.assistant.db.SessionEntity>,
    currentSessionId: String,
    onDismiss: () -> Unit,
    onNewSession: () -> Unit,
    onSwitchSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onCloseSession: (String) -> Unit,
) {
    val active = sessions.filter { it.status == "active" }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeuralSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = { Text("Sessions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // New session
                Surface(
                    color = MatrixGreen.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    onClick = onNewSession,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = MatrixGreen, modifier = Modifier.size(18.dp))
                        Text("New Session", style = MaterialTheme.typography.bodyMedium, color = MatrixGreen)
                    }
                }

                if (active.isNotEmpty()) {
                    HorizontalDivider(color = GridLine, thickness = 0.5.dp)
                    Text("Switch session", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                }

                active.forEach { s ->
                    val isCurrent = s.sessionId == currentSessionId
                    Surface(
                        color = if (isCurrent) MatrixGreen.copy(alpha = 0.1f) else NeuralSurfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (editingId == s.sessionId) {
                            // Inline rename
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                OutlinedTextField(
                                    value = editName,
                                    onValueChange = { editName = it },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = MatrixGreen.copy(alpha = 0.5f),
                                        cursorColor = MatrixGreen,
                                    ),
                                )
                                IconButton(onClick = {
                                    if (editName.isNotBlank()) onRenameSession(s.sessionId, editName.trim())
                                    editingId = null
                                }) {
                                    Icon(Icons.Default.Check, contentDescription = "Save name", tint = MatrixGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    color = androidx.compose.ui.graphics.Color.Transparent,
                                    onClick = { onSwitchSession(s.sessionId) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(
                                            if (isCurrent) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                                            contentDescription = null,
                                            tint = if (isCurrent) MatrixGreen else TextTertiary,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Column {
                                            Text(
                                                s.displayName.ifBlank { "Untitled" },
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (isCurrent) MatrixGreen else TextPrimary,
                                                maxLines = 1,
                                            )
                                            Text(
                                                "${s.messageCount} msgs" + if (s.linkedWorkspace.isNotBlank()) " · ${s.linkedWorkspace}" else "",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = TextTertiary,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                // Rename (pen)
                                IconButton(onClick = { editingId = s.sessionId; editName = s.displayName }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Rename", tint = TextTertiary, modifier = Modifier.size(16.dp))
                                }
                                // Close (archive)
                                IconButton(onClick = { onCloseSession(s.sessionId) }) {
                                    Icon(Icons.Default.Close, contentDescription = "Close session", tint = PulsingRed, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = MatrixGreen) }
        },
    )
}

@Composable
private fun ChatShellSessionToggle(
    showShell: Boolean,
    shellCount: Int,
    onChat: () -> Unit,
    onShell: () -> Unit,
    onSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = NeuralSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(2.dp)) {
            ToggleSegment(
                label = "Chat",
                selected = !showShell,
                modifier = Modifier.weight(1f),
                onClick = onChat,
            )
            ToggleSegment(
                label = if (shellCount > 0) "Shell ($shellCount)" else "Shell",
                selected = showShell,
                modifier = Modifier.weight(1f),
                onClick = onShell,
            )
            // Session is an action (opens the switcher), not a persistent view mode.
            ToggleSegment(
                label = "Session",
                selected = false,
                modifier = Modifier.weight(1f),
                onClick = onSession,
                trailingIcon = Icons.Default.ArrowDropDown,
            )
        }
    }
}

@Composable
private fun ToggleSegment(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Surface(
        color = if (selected) MatrixGreen.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent,
        shape = RoundedCornerShape(6.dp),
        onClick = onClick,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MatrixGreen else TextTertiary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = TextTertiary,
                )
            }
        }
    }
}

/** Facebook-style short timestamp: time of day for today, else date + time. */
private fun formatMessageTime(ms: Long): String {
    return try {
        val now = System.currentTimeMillis()
        val sameDay = android.text.format.DateUtils.isToday(ms)
        val flags = if (sameDay) {
            android.text.format.DateUtils.FORMAT_SHOW_TIME
        } else {
            android.text.format.DateUtils.FORMAT_SHOW_DATE or
                android.text.format.DateUtils.FORMAT_SHOW_TIME or
                android.text.format.DateUtils.FORMAT_ABBREV_ALL
        }
        android.text.format.DateUtils.formatDateTime(null, ms, flags)
    } catch (_: Exception) {
        ""
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(message: ChatMessage) {
    val isUser = message.role == MessageRole.USER
    val isTool = message.role == MessageRole.TOOL
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    val copyText = if (isTool) (message.toolResult ?: message.content) else message.content
    val doCopy = {
        clipboard.setText(AnnotatedString(copyText))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        // Small timestamp above each message, Facebook-style.
        Text(
            text = formatMessageTime(message.timestamp),
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom,
        ) {
            // My messages: copy button just to the LEFT of the bubble.
            if (isUser) {
                CopyChip(onClick = { doCopy() })
                Spacer(Modifier.width(2.dp))
            }
            Surface(
                shape = RoundedCornerShape(
                    topStart = 12.dp,
                    topEnd = 12.dp,
                    bottomStart = if (isUser) 12.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 12.dp,
                ),
                color = when {
                    isTool -> TerminalAmber.copy(alpha = 0.1f)
                    isUser -> MatrixGreen.copy(alpha = 0.15f)
                    else -> NeuralSurfaceVariant
                },
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .combinedClickable(onClick = {}, onLongClick = { doCopy() }),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    // Attached images/audio the user sent with this message — shown so it's
                    // clear the media was included and handed to the model.
                    if (message.mediaPaths.isNotEmpty()) {
                        MessageMedia(message.mediaPaths)
                        if (message.content.isNotBlank()) Spacer(Modifier.height(8.dp))
                    }
                    if (message.role == MessageRole.SYSTEM) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextTertiary,
                        )
                    } else if (isTool) {
                        Text(
                            text = "🛠 ${message.content.take(500)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TerminalAmber,
                        )
                    } else {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isUser) MatrixGreen else TextPrimary,
                        )
                    }

                    if (message.toolCalls.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        for (call in message.toolCalls) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = ElectricBlue.copy(alpha = 0.1f),
                            ) {
                                Text(
                                    text = "⚡ ${call.name}(${call.arguments.take(80)})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ElectricBlue,
                                    modifier = Modifier.padding(6.dp),
                                )
                            }
                        }
                    }

                    // Clickable source buttons for any web resources this message referenced
                    // (pages read/cited during research). Tapping opens the page in a browser.
                    if (!isUser && !isTool && message.role != MessageRole.SYSTEM) {
                        val sourceUrls = remember(message.sources, message.content) {
                            (message.sources + webUrlRegex.findAll(message.content).map { it.value.trimEnd('.', ',', ';', ')') })
                                .distinct().take(6)
                        }
                        if (sourceUrls.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Sources",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextTertiary,
                            )
                            for (url in sourceUrls) {
                                Spacer(Modifier.height(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = ElectricBlue.copy(alpha = 0.12f),
                                    modifier = Modifier.clickable {
                                        runCatching { uriHandler.openUri(url) }
                                    },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.OpenInNew,
                                            contentDescription = null,
                                            tint = ElectricBlue,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = prettyUrl(url),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = ElectricBlue,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // Model messages: copy button just to the RIGHT of the bubble.
            if (!isUser) {
                Spacer(Modifier.width(2.dp))
                CopyChip(onClick = { doCopy() })
            }
        }
    }
}

@Composable
private fun CopyChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = NeuralBackground.copy(alpha = 0.5f),
        shape = RoundedCornerShape(6.dp),
        onClick = onClick,
        modifier = modifier.padding(2.dp),
    ) {
        Icon(
            imageVector = Icons.Default.ContentCopy,
            contentDescription = "Copy message",
            tint = TextTertiary,
            modifier = Modifier.padding(3.dp).size(15.dp),
        )
    }
}

@Composable
private fun StreamingBubble(text: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "cursorBlink")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 4.dp, topEnd = 12.dp,
                bottomStart = 4.dp, bottomEnd = 12.dp,
            ),
            color = NeuralSurfaceVariant,
            modifier = Modifier.fillMaxWidth(0.9f),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "▍",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MatrixGreen.copy(alpha = cursorAlpha),
                )
            }
        }
    }
}

// --- Live "executing command" chip — tap to jump to the Shell tab and watch it run. ---

@Composable
private fun RunningCommandChip(command: String, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "cmdPulse")
    val pulse by transition.animateFloat(
        initialValue = 0.4f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
        label = "cmdPulse",
    )
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = ElectricBlue.copy(alpha = 0.12f),
        border = androidx.compose.foundation.BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(0.9f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Terminal,
                contentDescription = null,
                tint = ElectricBlue.copy(alpha = pulse),
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Running · tap to open Shell",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricBlue,
                )
                Text(
                    text = command,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ElectricBlue,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// --- Attached media rendered inside a sent message bubble ---

@Composable
private fun MessageMedia(paths: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (path in paths) {
            val ext = path.substringAfterLast('.', "").lowercase()
            val isImage = ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif")
            if (isImage) {
                val bmp = remember(path) {
                    runCatching {
                        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                        android.graphics.BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
                    }.getOrNull()
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = "Attached image",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .clip(RoundedCornerShape(10.dp)),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    MediaFallbackChip(Icons.Default.Image, path.substringAfterLast('/'))
                }
            } else {
                val icon = if (ext in setOf("wav", "mp3", "m4a", "ogg", "flac", "aac"))
                    Icons.Default.AudioFile else Icons.Default.InsertDriveFile
                MediaFallbackChip(icon, path.substringAfterLast('/'))
            }
        }
    }
}

@Composable
private fun MediaFallbackChip(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(NeuralSurfaceVariant)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MatrixGreen, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(name, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
}

// --- Staged attachment chips (shown above the input until the message is sent) ---

@Composable
private fun AttachmentStrip(
    attachments: List<StagedAttachment>,
    isRecording: Boolean,
    onRemove: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isRecording) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PulsingRed.copy(alpha = 0.15f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Default.Mic, null, tint = PulsingRed, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Recording — tap ⏹ to stop", color = PulsingRed, style = MaterialTheme.typography.labelMedium)
            }
        }
        attachments.forEachIndexed { i, att ->
            AttachmentChip(att) { onRemove(i) }
        }
    }
}

@Composable
private fun AttachmentChip(att: StagedAttachment, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(NeuralSurfaceVariant)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (att.kind == "image") {
            val bmp = remember(att.path) {
                runCatching {
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                    android.graphics.BitmapFactory.decodeFile(att.path, opts)?.asImageBitmap()
                }.getOrNull()
            }
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = att.name,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Icon(Icons.Default.Image, null, tint = MatrixGreen, modifier = Modifier.size(28.dp))
            }
        } else {
            Icon(
                imageVector = if (att.kind == "audio") Icons.Default.AudioFile else Icons.Default.InsertDriveFile,
                contentDescription = null,
                tint = MatrixGreen,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = att.name.let { if (it.length > 18) it.take(16) + "…" else it },
            color = TextSecondary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.Default.Close,
            contentDescription = "Remove",
            tint = TextTertiary,
            modifier = Modifier.size(18.dp).clip(CircleShape).clickable { onRemove() },
        )
    }
}

// URLs cited in a message body; combined with tracked sources for the "Sources" buttons.
private val webUrlRegex = Regex("""https?://[^\s<>"')\]]+""")

/** A short, human-friendly label for a source URL: domain + a hint of the path. */
private fun prettyUrl(url: String): String = runCatching {
    val u = java.net.URI(url)
    val host = (u.host ?: url).removePrefix("www.")
    val path = (u.path ?: "").trimEnd('/')
    if (path.isBlank() || path == "") host else host + (if (path.length > 24) path.take(24) + "…" else path)
}.getOrDefault(url).take(48)
