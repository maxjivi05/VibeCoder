package com.coding.assistant.agent

import android.content.Context
import android.net.Uri
import android.util.Log
import com.coding.assistant.ai.*
import com.coding.assistant.db.AppDatabase
import com.coding.assistant.db.ChatMessageEntity
import com.coding.assistant.db.SessionEntity
import com.coding.assistant.db.ToolLogEntity
import com.coding.assistant.ui.components.DiffHunk
import com.coding.assistant.ui.components.DiffLine
import com.coding.assistant.ui.components.DiffLineType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*

private const val TAG = "AgentLoop"

data class AgentState(
    val isThinking: Boolean = false,
    val currentTool: String? = null,
    val contextUtilization: Float = 0f,
    val messageCount: Int = 0,
    val lastError: String? = null,
    val streamingText: String = "",
    val isStreaming: Boolean = false,
    // The shell command currently executing (for the live, clickable "running command" chip
    // in the chat that jumps to the Shell tab). Null when no command is running.
    val runningCommand: String? = null,
    val pendingDiff: DiffProposal? = null,
    val sessionName: String = "New Session",
    val linkedWorkspace: String = "",
    // Accumulated reasoning + tool I/O for the current turn — shown (collapsed) in the
    // "Model Thinking" card, kept out of the chat transcript.
    val thinkingText: String = "",
)

data class DiffProposal(
    val filePath: String,
    val findRegex: String,
    val replaceString: String,
    val originalContent: String,
    val proposedContent: String,
    val diffHunks: List<DiffHunk>,
)

class AgentLoop(
    val session: GemmaSession,
    val engine: LlamaEngine,
    private val toolRegistry: ToolRegistry,
    private val contextCompressor: ContextCompressor,
    private val db: AppDatabase,
    sessionId: String = "session_${System.currentTimeMillis()}",
    sessionName: String = "Session",
    /** Shared shell — tagged with the active session so its log is per-session. */
    private val shell: com.coding.assistant.agent.tools.SimpleShell? = null,
) {
    /** Active session id — mutable so the user can switch between sessions. */
    var sessionId: String = sessionId
        private set(value) {
            field = value
            shell?.sessionTag = value
        }
    private val _state = MutableStateFlow(AgentState(sessionName = sessionName))
    val state: StateFlow<AgentState> = _state

    val messages: StateFlow<List<ChatMessage>> = session.messages

    private val streamer get() = engine.getStreamer()
    private val json = Json { ignoreUnknownKeys = true }
    private val functionParser = FunctionCallingInterpreter()

    private var autoCommitEnabled = false
    private var diffApprovalEnabled = true

    // Non-busy-wait diff approval mechanism
    private var pendingApproval: CompletableDeferred<Boolean>? = null

    // Serialize agent runs: only one runAgent at a time
    private val agentMutex = Mutex()
    private val agentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile
    private var currentAgentJob: Job? = null

    init {
        shell?.sessionTag = sessionId
        // Register session in database
        CoroutineScope(Dispatchers.IO).launch {
            try {
                db.sessionDao().upsert(
                    SessionEntity(
                        sessionId = sessionId,
                        displayName = sessionName,
                    )
                )
            } catch (e: Exception) { Log.w(TAG, "session upsert failed", e) }
        }
    }

    companion object {
        private const val COMPRESSION_THRESHOLD = 0.7f
        // Max tool-call rounds per user turn before the agent stops (prevents runaway loops).
        private const val MAX_TOOL_ROUNDS = 16
        // Repaint the live answer bubble at most this often. Writing a StateFlow (and
        // rebuilding the accumulated String) on every single token made a long answer
        // quadratic and flooded Compose with thousands of recompositions.
        private const val UI_STREAM_INTERVAL_MS = 50L
    }

    fun setAutoCommit(enabled: Boolean) { autoCommitEnabled = enabled }
    fun setDiffApproval(enabled: Boolean) { diffApprovalEnabled = enabled }

    /**
     * Supplies the current workspace/repository description, re-read at the start of every
     * user turn. Wiring it here rather than only on an "active project changed" event means
     * the model can't answer from a snapshot taken before the user opened a repo, switched
     * branch, or added a remote.
     */
    var workspaceContextProvider: (() -> String)? = null

    fun updateWorkspaceFileAccess(context: Context, rootUri: Uri?, rootName: String?) {
        toolRegistry.setWorkspace(context, rootUri, rootName)
        if (context is com.coding.assistant.MainApplication) {
            toolRegistry.setGitEnv(context.gitCredentialManager.getAuthEnv())
        }
    }

    // ==================================================================
    // MAIN ENTRY POINT
    // ==================================================================

    fun processUserMessage(userText: String, mediaPaths: List<String> = emptyList()) {
        // Cancelling the coroutine alone doesn't stop the native decode loop — it is a
        // blocking JNI call. Without this the old generation keeps running to its token
        // limit and keeps pushing text into the shared streamer, which the new turn's
        // collector then picks up as if it were its own output.
        currentAgentJob?.cancel()
        engine.requestCancel()
        currentAgentJob = agentScope.launch {
            withContext(Dispatchers.IO) {
                // Refresh the workspace/repo description before the model sees the turn.
                workspaceContextProvider?.let { provider ->
                    runCatching {
                        val ctx = provider()
                        session.setWorkspaceContext(ctx)
                        // One line so a "it doesn't know my repo" report is diagnosable from
                        // logcat without guessing what the model was actually told.
                        Log.i(TAG, "workspace context: ${ctx.lineSequence().take(5).joinToString(" | ")}")
                    }.onFailure { Log.w(TAG, "workspace context refresh failed", it) }
                }
                session.addUserMessage(userText, mediaPaths)

                try {
                    db.chatDao().insertMessage(
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = "USER",
                            content = userText,
                            tokenCount = session.countTokens(userText),
                        )
                    )
                    db.sessionDao().touch(sessionId)
                } catch (e: Exception) { Log.w(TAG, "persist user message failed", e) }

                _state.value = _state.value.copy(messageCount = session.getHistory().size)

                // Serialize agent runs so back-to-back messages don't crash
                agentMutex.withLock {
                    runAgent()
                }
            }
        }
    }

    fun cancelGeneration() {
        currentAgentJob?.cancel()
        currentAgentJob = null
        engine.requestCancel()
    }

    // ==================================================================
    // AGENT LOOP
    // ==================================================================

    private fun appendThinking(text: String) {
        if (text.isBlank()) return
        val cur = _state.value.thinkingText
        val sep = if (cur.isEmpty() || cur.endsWith("\n")) "" else "\n"
        _state.value = _state.value.copy(thinkingText = (cur + sep + text).takeLast(24_000))
    }

    // Web resources referenced during the current user turn (pages read / cited), shown
    // as clickable source buttons on the final assistant message.
    private val turnSources = LinkedHashSet<String>()

    /**
     * Run one generation. Streams into the live bubble for the UI and returns the engine's
     * COMPLETE output — the stream is lossy under back-pressure, so it must never be what
     * tool calls get parsed from.
     */
    private suspend fun generateOnce(
        prompt: String,
        mediaPaths: List<String>,
    ): LlamaEngine.GenerationResult = coroutineScope {
        val partial = StringBuilder()
        var lastEmit = 0L
        val collectorJob = launch(Dispatchers.Default) {
            streamer.textFlow
                .takeWhile { it != NpuStreamer.STREAM_END && it != NpuStreamer.STREAM_ERROR }
                .collect { chunk ->
                    partial.append(chunk)
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= UI_STREAM_INTERVAL_MS) {
                        lastEmit = now
                        _state.value = _state.value.copy(streamingText = partial.toString())
                    }
                }
        }
        val result = try {
            withContext(Dispatchers.IO) {
                engine.generate(prompt, mediaPaths, keepHeadTokens = session.systemTokenCount())
            }
        } finally {
            // Never join(): if the terminating sentinel was emitted before this collector
            // subscribed (SharedFlow drops emissions with no subscribers), joining would
            // block forever and leave the UI stuck on "thinking".
            collectorJob.cancel()
        }
        result
    }

    private suspend fun runAgent(): String {
        var finalResponse = ""
        // Fresh thinking transcript for this user turn.
        _state.value = _state.value.copy(thinkingText = "")
        turnSources.clear()

        // Loop guards: cap the number of tool-call rounds per user turn, and break out if
        // the model repeats the exact same tool call — both prevent runaway loops that burn
        // context and time on a task the model can't make progress on.
        var toolRounds = 0
        var lastCallSig: String? = null
        var repeatCount = 0

        // A turn carrying an attached image/audio is a direct "look and answer" request.
        // The model answers it correctly, then — nudged by the tool-first system prompt —
        // often tacks on a spurious tool call (e.g. `ls`). That demotes the real answer to
        // hidden "thinking" and lets an unrelated tool result become the visible reply. On a
        // media turn we therefore treat the model's prose as the final answer.
        val turnHasMedia = session.currentTurnHasMedia()

        while (true) {
            checkAndCompressContext()
            // Hard guarantee: never hand the native engine a prompt larger than it can
            // hold. The budget comes from the engine so it can't drift out of sync with
            // the generation reserve the native side computes from the same number.
            session.ensureFitsContext(engine.promptBudgetTokens)

            _state.value = _state.value.copy(isThinking = true, isStreaming = true, streamingText = "")

            val prompt = session.buildPrompt()
            val genResult = generateOnce(prompt, session.collectMediaPaths())

            // Generation finished. Stop the "streaming" flag but KEEP streamingText so the
            // live answer bubble stays on screen until the committed message replaces it —
            // this is what makes the bubble persist instead of vanishing when typing ends.
            // Snap it to the authoritative text first: the streamed copy can be missing
            // chunks the UI never received, and it is also 50ms behind the last token.
            _state.value = _state.value.copy(
                isStreaming = false,
                lastError = genResult.error,
                streamingText = genResult.text.ifBlank { _state.value.streamingText },
            )

            // Strip any hallucinated turn markers the model appends after its answer.
            val responseText = genResult.text
                .substringBefore("<|user|>")
                .substringBefore("<|system|>")
                .substringBefore("<|assistant|>")
                .substringBefore("<end_of_turn>")
                .substringBefore("<|im_end|>")
                .substringBefore("<|eot_id|>")
                .trim()

            // Nothing usable came back: surface the real reason rather than committing an
            // empty assistant bubble (which is what a failed media encode used to produce).
            if (responseText.isEmpty()) {
                val why = genResult.error ?: streamer.lastError
                    ?: "the model returned an empty response"
                Log.w(TAG, "empty generation: $why")
                val msg = "⚠️ I couldn't produce a response — $why."
                session.addAssistantMessage(msg)
                _state.value = _state.value.copy(isThinking = false, streamingText = "")
                finalResponse = msg
                persistAssistant(msg)
                break
            }

            // --- PARSE FUNCTION CALLS from the model's text output ---
            when (val parseResult = functionParser.parse(responseText)) {
                is FunctionCallingInterpreter.ParseResult.FunctionCallDetected -> {
                    val prose = functionParser.stripCallSyntax(responseText)
                    // On a media turn, the leading prose IS the answer — surface it and stop
                    // instead of running the spurious tool call the model tacked on.
                    if (turnHasMedia && prose.length >= 20) {
                        extractUrls(prose).forEach { turnSources.add(it) }
                        session.addAssistantMessage(prose, sources = turnSources.toList().take(8))
                        _state.value = _state.value.copy(isThinking = false, streamingText = "")
                        finalResponse = prose
                        persistAssistant(prose)
                        break
                    }
                    toolRounds++
                    // Stuck-loop detection: the exact same tool call(s) repeated back-to-back.
                    val sig = parseResult.calls.joinToString(";") { "${it.name}(${it.arguments})" }
                    if (sig == lastCallSig) repeatCount++ else { repeatCount = 0; lastCallSig = sig }

                    if (repeatCount >= 2 || toolRounds > MAX_TOOL_ROUNDS) {
                        val reason = if (repeatCount >= 2)
                            "I'm repeating the same step without making progress"
                        else "I've hit the step limit for one turn (${MAX_TOOL_ROUNDS} tool calls)"
                        // Keep whatever the model reasoned this round, plus a stop notice.
                        val msg = buildString {
                            if (prose.isNotEmpty()) { append(prose); append("\n\n") }
                            append("⚠️ Stopping here: $reason. Tell me how you'd like to proceed, " +
                                "or break the task into smaller steps.")
                        }
                        session.addAssistantMessage(msg)
                        _state.value = _state.value.copy(isThinking = false, streamingText = "")
                        finalResponse = msg
                        persistAssistant(msg)
                        break
                    }

                    // This round's prose is intermediate reasoning → it belongs in the
                    // thinking view, so clear the live answer bubble before running tools.
                    _state.value = _state.value.copy(streamingText = "")
                    appendThinking(responseText.trim())
                    val callsToExecute = handleToolCalls(prose, parseResult.calls)
                    executeToolCalls(callsToExecute)
                }
                is FunctionCallingInterpreter.ParseResult.TextOnly -> {
                    // Any URLs the model cited in its answer count as referenced sources too.
                    extractUrls(responseText).forEach { turnSources.add(it) }
                    // Commit the final answer FIRST, then clear the live stream — the committed
                    // bubble is already on screen, so it never blinks out.
                    session.addAssistantMessage(responseText, sources = turnSources.toList().take(8))
                    _state.value = _state.value.copy(isThinking = false, streamingText = "")
                    finalResponse = responseText
                    persistAssistant(responseText)
                    break
                }
            }
        }

        _state.value = _state.value.copy(
            contextUtilization = session.getContextUtilization(),
        )

        return finalResponse
    }

    private suspend fun persistAssistant(content: String, toolCallsJson: String? = null) {
        try {
            db.chatDao().insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "ASSISTANT",
                    content = content,
                    toolCallsJson = toolCallsJson,
                    tokenCount = session.countTokens(content),
                )
            )
        } catch (e: Exception) { Log.w(TAG, "persist assistant message failed", e) }
    }

    private val urlRegex = Regex("""https?://[^\s<>"')\]]+""")

    private fun extractUrls(text: String): List<String> =
        urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ';', ':') }.distinct().toList()

    /** Record the web resources actually read this turn as citable sources. */
    private fun collectSources(args: Map<String, Any>, result: ToolResult) {
        val q = args["query"]?.toString()?.trim().orEmpty()
        if (q.startsWith("http")) {
            turnSources.add(q)                          // an explicit page read
            return
        }
        val deep = args["deep"] == true || args["deep"]?.toString() == "true"
        if (deep && result is ToolResult.Success) {
            // deep mode auto-reads the top hits, marked as "### Title (URL)".
            Regex("""###[^\n(]*\((https?://[^)\s]+)\)""").findAll(result.output)
                .forEach { turnSources.add(it.groupValues[1]) }
        }
    }

    private suspend fun handleToolCalls(
        prose: String,
        calls: List<FunctionCall>,
    ): List<Pair<FunctionCall, Map<String, Any>>> {
        // Store the model's PROSE only. The calls travel in the structured field and are
        // re-rendered once by buildPrompt; keeping the raw call text in the content too
        // showed the model its own call twice, in two syntaxes, every turn.
        session.addAssistantMessage(prose, calls)
        val callsJson = runCatching {
            json.encodeToString(ListSerializer(FunctionCall.serializer()), calls)
        }.getOrNull()
        persistAssistant(prose, callsJson)
        return calls.map { call -> call to parseArgs(call.arguments) }
    }

    private suspend fun executeToolCalls(calls: List<Pair<FunctionCall, Map<String, Any>>>) {
        for ((call, args) in calls) {
            // Surface the live command in the chat (clickable → Shell tab). For shell calls
            // show the actual command; for other tools show a readable summary.
            val runningLabel = when (call.name) {
                "run_shell_command" -> args["command"]?.toString()?.trim()
                "execute_web_research" -> "web: ${args["query"]?.toString()?.trim().orEmpty()}"
                "read_file", "write_file", "edit_workspace_file" ->
                    "${call.name}: ${args["filePath"]?.toString()?.trim().orEmpty()}"
                else -> call.name
            }?.takeIf { it.isNotBlank() }
            _state.value = _state.value.copy(currentTool = call.name, runningCommand = runningLabel)
            val argPreview = args.entries.joinToString(", ") { "${it.key}=${it.value}" }.take(160)
            appendThinking("🔧 ${call.name}($argPreview)")

            val startTime = System.currentTimeMillis()
            val result = if (call.name == "edit_workspace_file" && diffApprovalEnabled) {
                requestDiffApprovalAndExecute(call, args)
            } else {
                toolRegistry.execute(call.name, args)
            }
            val duration = System.currentTimeMillis() - startTime
            session.addToolResult(call.id, formatToolResult(result))
            persistToolLog(call, args, result, duration)

            if (call.name == "execute_web_research") collectSources(args, result)
            appendThinking(formatToolResult(result).take(1200))

            _state.value = _state.value.copy(currentTool = null, runningCommand = null)
        }
    }

    // ==================================================================
    // DIFF APPROVAL
    // ==================================================================

    private suspend fun requestDiffApprovalAndExecute(
        call: FunctionCall,
        args: Map<String, Any>,
    ): ToolResult {
        val filePath = args["filePath"]?.toString() ?: ""
        val findRegex = args["findRegex"]?.toString() ?: ""
        val replaceString = args["replaceString"]?.toString() ?: ""

        if (filePath.isBlank() || findRegex.isBlank()) {
            return toolRegistry.execute(call.name, args)
        }

        val originalContent = readFileContent(filePath)
        val diff = computeDiff(filePath, originalContent, findRegex, replaceString)

        // If no diff (regex didn't match), execute directly without approval
        if (diff == null) {
            return toolRegistry.execute(call.name, args)
        }

        // A previous request that never got an answer (session switched, turn cancelled)
        // would otherwise be left dangling with a coroutine parked on it forever.
        pendingApproval?.complete(false)

        // Present diff to user and wait for approval (suspends here)
        val approval = CompletableDeferred<Boolean>()
        pendingApproval = approval
        _state.value = _state.value.copy(
            pendingDiff = DiffProposal(
                filePath = filePath,
                findRegex = findRegex,
                replaceString = replaceString,
                originalContent = originalContent,
                proposedContent = diff.second,
                diffHunks = diff.first,
            )
        )

        val approved = try {
            approval.await()
        } finally {
            if (pendingApproval === approval) pendingApproval = null
            _state.value = _state.value.copy(pendingDiff = null)
        }

        return if (approved) {
            toolRegistry.execute(call.name, args)
        } else {
            ToolResult.Error("User rejected the proposed changes to $filePath")
        }
    }

    fun approveDiff(approved: Boolean) {
        pendingApproval?.complete(approved)
    }

    // ==================================================================
    // TOOL PERSISTENCE
    // ==================================================================

    private suspend fun persistToolLog(
        call: FunctionCall,
        args: Map<String, Any>,
        result: ToolResult,
        durationMs: Long = 0,
    ) {
        try {
            db.toolLogDao().insert(
                ToolLogEntity(
                    sessionId = sessionId,
                    toolName = call.name,
                    argumentsJson = call.arguments,
                    resultText = formatToolResult(result),
                    durationMs = durationMs,
                    success = result is ToolResult.Success,
                )
            )
        } catch (e: Exception) { Log.w(TAG, "persist tool log failed", e) }
    }

    // ==================================================================
    // HELPERS
    // ==================================================================

    private fun parseArgs(argsJson: String): Map<String, Any> {
        return try {
            val obj = json.parseToJsonElement(argsJson).jsonObject
            obj.mapValues { (_, v) ->
                when (v) {
                    is JsonPrimitive -> when {
                        v.isString -> v.content
                        v.content == "true" -> true
                        v.content == "false" -> false
                        else -> v.content.toDoubleOrNull() ?: v.content
                    }
                    else -> v.toString()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not parse tool args: ${argsJson.take(200)}", e)
            emptyMap()
        }
    }

    private fun formatToolResult(result: ToolResult): String = when (result) {
        is ToolResult.Success -> result.output
        is ToolResult.Error -> "Error: ${result.message}"
    }

    private suspend fun checkAndCompressContext() {
        val util = session.getContextUtilization()
        _state.value = _state.value.copy(contextUtilization = util)

        if (util < COMPRESSION_THRESHOLD) return

        val history = session.getHistory()
        val prep = contextCompressor.prepareCompression(history)
        if (prep.toSummarize.isEmpty()) return

        // Run an isolated generation sweep to summarize the evicted span.
        val summary = if (prep.summarizationPrompt.isNotBlank()) {
            summarize(prep.summarizationPrompt)
        } else ""

        val result = contextCompressor.applyCompression(summary, prep)

        try {
            db.contextSnapshotDao().insert(
                contextCompressor.buildSnapshotEntity(
                    sessionId = sessionId,
                    result = result,
                    prep = prep,
                    utilizationBefore = util,
                )
            )
        } catch (e: Exception) { Log.w(TAG, "persist context snapshot failed", e) }

        // Swap in the compressed history wholesale. Replaying it through addUserMessage /
        // addAssistantMessage used to drop the summary entirely (it is not a USER/ASSISTANT
        // turn) along with media paths, sources and visibility flags — so compression cost a
        // full summarization pass and then threw the summary away.
        session.replaceHistory(result.retainedMessages)
        Log.i(TAG, "compressed context: ${result.evictedCount} messages evicted, " +
            "${result.tokenSavings} tokens saved")

        _state.value = _state.value.copy(
            contextUtilization = session.getContextUtilization(),
        )
    }

    /**
     * Runs a self-contained generation sweep to produce a summary text. Uses the engine
     * directly (no UI streaming) and takes the authoritative returned string.
     */
    private suspend fun summarize(prompt: String): String = withContext(Dispatchers.IO) {
        engine.generate(prompt).text.trim()
    }

    // ==================================================================
    // FILE DIFF UTILITIES
    // ==================================================================

    private fun readFileContent(filePath: String): String {
        return toolRegistry.readText(filePath).getOrElse { "" }
    }

    private fun computeDiff(
        filePath: String,
        original: String,
        findRegex: String,
        replaceString: String,
    ): Pair<List<DiffHunk>, String>? {
        return try {
            val regex = Regex(findRegex, setOf(RegexOption.MULTILINE))
            val modified = original.replace(regex, replaceString)
            if (modified == original) return null

            val origLines = original.lines()
            val modLines = modified.lines()
            val lines = mutableListOf<DiffLine>()

            val maxLen = maxOf(origLines.size, modLines.size)
            for (i in 0 until maxLen) {
                val orig = origLines.getOrElse(i) { "" }
                val mod = modLines.getOrElse(i) { "" }
                when {
                    i >= origLines.size -> lines.add(
                        DiffLine(DiffLineType.ADDITION, null, i + 1, mod)
                    )
                    i >= modLines.size -> lines.add(
                        DiffLine(DiffLineType.DELETION, i + 1, null, orig)
                    )
                    orig != mod -> {
                        lines.add(DiffLine(DiffLineType.DELETION, i + 1, i + 1, orig))
                        lines.add(DiffLine(DiffLineType.ADDITION, i + 1, i + 1, mod))
                    }
                    else -> lines.add(
                        DiffLine(DiffLineType.UNCHANGED, i + 1, i + 1, orig)
                    )
                }
            }

            val diffHunk = DiffHunk(filePath = filePath, hunks = lines.take(200))
            Pair(listOf(diffHunk), modified)
        } catch (e: Exception) {
            Log.w(TAG, "diff computation failed for $filePath", e)
            null
        }
    }

    /** All sessions (any status), newest first. */
    val sessions: Flow<List<SessionEntity>> = db.sessionDao().getAllSessions()

    /** Persist the current session's metadata without clobbering status/createdMs. */
    private suspend fun persistCurrentMeta() {
        try {
            val existing = db.sessionDao().getSession(sessionId)
            val row = (existing ?: SessionEntity(sessionId, _state.value.sessionName)).copy(
                displayName = _state.value.sessionName,
                messageCount = _state.value.messageCount,
                lastActiveMs = System.currentTimeMillis(),
                linkedWorkspace = _state.value.linkedWorkspace,
            )
            db.sessionDao().upsert(row)
        } catch (e: Exception) { Log.w(TAG, "persist session meta failed", e) }
    }

    /** Rebuild the in-memory conversation from a session's persisted messages. */
    private suspend fun loadSessionMessages(sid: String) {
        val rows = try {
            db.chatDao().getMessagesOnce(sid)
        } catch (e: Exception) {
            Log.w(TAG, "load session messages failed", e); emptyList()
        }
        session.reset()
        for (r in rows) {
            when (r.role) {
                "USER" -> session.addUserMessage(r.content)
                "ASSISTANT" -> {
                    val calls = r.toolCallsJson?.let {
                        runCatching {
                            json.decodeFromString(ListSerializer(FunctionCall.serializer()), it)
                        }.getOrNull()
                    } ?: emptyList()
                    session.addAssistantMessage(r.content, calls)
                }
                "TOOL" -> session.addToolResult("", r.toolResult ?: r.content)
                else -> {}
            }
        }
    }

    /** Start a fresh, empty session and make it active. */
    suspend fun startNewSession(name: String = "New Session") {
        persistCurrentMeta()
        cancelGeneration()
        sessionId = "session_${System.currentTimeMillis()}"
        session.reset()
        try {
            db.sessionDao().upsert(SessionEntity(sessionId = sessionId, displayName = name))
        } catch (e: Exception) { Log.w(TAG, "new session upsert failed", e) }
        _state.value = _state.value.copy(
            sessionName = name,
            messageCount = 0,
            contextUtilization = 0f,
            linkedWorkspace = "",
        )
    }

    /** Switch to an existing session, restoring its conversation. */
    suspend fun switchToSession(targetId: String) {
        if (targetId == sessionId) return
        persistCurrentMeta()
        cancelGeneration()
        val target = db.sessionDao().getSession(targetId) ?: return
        sessionId = targetId
        loadSessionMessages(targetId)
        try {
            db.sessionDao().touch(targetId)
            db.sessionDao().setStatus(targetId, "active")
        } catch (e: Exception) { Log.w(TAG, "session switch bookkeeping failed", e) }
        _state.value = _state.value.copy(
            sessionName = target.displayName,
            messageCount = session.getHistory().count { it.role != MessageRole.SYSTEM },
            linkedWorkspace = target.linkedWorkspace,
            contextUtilization = session.getContextUtilization(),
        )
    }

    /** Rename any session (used by the pen icon in the switcher). */
    fun renameSession(targetId: String, name: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val existing = db.sessionDao().getSession(targetId)
                db.sessionDao().upsert((existing ?: SessionEntity(targetId, name)).copy(displayName = name))
            } catch (e: Exception) { Log.w(TAG, "rename session failed", e) }
        }
        if (targetId == sessionId) _state.value = _state.value.copy(sessionName = name)
    }

    /** Close (archive) a session. If it's the current one, move to another or start new. */
    suspend fun closeSession(targetId: String) {
        try {
            db.sessionDao().setStatus(targetId, "archived")
        } catch (e: Exception) { Log.w(TAG, "archive session failed", e) }
        if (targetId == sessionId) {
            val next = try {
                db.sessionDao().getAllSessionsOnce()
                    .filter { it.status == "active" && it.sessionId != targetId }
                    .maxByOrNull { it.lastActiveMs }
            } catch (e: Exception) { Log.w(TAG, "pick next session failed", e); null }
            if (next != null) switchToSession(next.sessionId) else startNewSession()
        }
    }

    fun setLinkedWorkspace(workspaceName: String) {
        _state.value = _state.value.copy(linkedWorkspace = workspaceName)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                db.sessionDao().setWorkspace(sessionId, workspaceName)
            } catch (e: Exception) { Log.w(TAG, "set linked workspace failed", e) }
        }
    }

    fun renameCurrentSession(name: String) = renameSession(sessionId, name)

    fun closeCurrentSession() {
        CoroutineScope(Dispatchers.IO).launch { closeSession(sessionId) }
    }

    fun clearContext() {
        session.reset()
        _state.value = _state.value.copy(
            contextUtilization = 0f,
            messageCount = 0,
        )
    }

    suspend fun compressNow() {
        checkAndCompressContext()
    }

    /** Tear down: stop generating and unload the model. Safe to call from onDestroy. */
    fun reset() {
        cancelGeneration()
        session.reset()
        _state.value = AgentState()
        // release() suspends until the in-flight decode loop has actually stopped, so the
        // native session is never freed while a generation still holds its pointers.
        CoroutineScope(Dispatchers.IO).launch { engine.release() }
    }
}
