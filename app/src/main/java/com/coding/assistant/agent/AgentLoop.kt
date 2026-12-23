package com.coding.assistant.agent

import android.content.Context
import android.util.Log
import com.coding.assistant.AppSettings
import com.coding.assistant.R
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.FunctionCall
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.ai.ModelOutput
import com.coding.assistant.ai.ModelReply
import com.coding.assistant.db.SessionEntity
import com.coding.assistant.db.ToolLogEntity
import com.coding.assistant.workspace.GitService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class AgentState(
    val busy: Boolean = false,
    val isCompressing: Boolean = false,
    val currentTool: String? = null,
    val runningCommand: String? = null,
    val streamingText: String = "",
    val thinkingText: String = "",
    val contextUtilization: Float = 0f,
    val pendingApproval: ApprovalRequest? = null,
    val sessionId: String = "",
    val sessionName: String = "",
    val linkedWorkspace: String = "",
    val notice: String? = null,
)

class AgentLoop(
    private val context: Context,
    val session: ChatSession,
    val engine: LlamaEngine,
    val workspace: ToolWorkspace,
    private val tools: ToolRegistry,
    private val store: SessionStore,
    private val settings: AppSettings,
    private val shell: SimpleShell,
    private val git: GitService,
    private val projectContext: (maxChars: Int) -> String,
    private val projectKey: () -> String,
    private val projectName: () -> String,
    private val openProject: suspend (key: String) -> Boolean,
) {
    private val compressor = ContextCompressor()
    private val interpreter = FunctionCallingInterpreter()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "agent task failed", error)
            _state.update { it.copy(notice = context.getString(R.string.agent_failed, error.message ?: error.javaClass.simpleName)) }
        },
    )
    private val turnMutex = Mutex()

    private val _state = MutableStateFlow(AgentState(sessionName = context.getString(R.string.new_session)))
    val state: StateFlow<AgentState> = _state
    val messages: StateFlow<List<ChatMessage>> = session.messages
    val sessions: Flow<List<SessionEntity>> = store.sessions
    val taskMemory: StateFlow<TaskMemory> = workspace.memory
    val changedFiles: StateFlow<List<String>> = workspace.checkpoints.changedFiles

    @Volatile private var turnJob: Job? = null
    @Volatile private var approval: CompletableDeferred<Boolean>? = null
    private val turnSources = LinkedHashSet<String>()

    init {
        session.taskState = { workspace.memory.value.render() }
        session.notices = listOf(
            R.string.agent_repeating, R.string.agent_step_limit, R.string.agent_failed, R.string.agent_empty,
        ).map { context.resources.getText(it).toString().substringBefore('%').trim() }.filter { it.length >= MIN_NOTICE }
        session.stoppedMark = context.getString(R.string.agent_stopped)
        useSession(newId())
    }

    private fun newId() = "session_${System.currentTimeMillis()}"

    private fun useSession(id: String) {
        shell.sessionTag = id
        _state.update { it.copy(sessionId = id) }
    }

    private val sessionId: String get() = _state.value.sessionId

    private fun replaceTurn(block: suspend () -> Unit): Job = synchronized(this) {
        val previous = turnJob
        scope.launch {
            previous?.cancelAndJoin()
            turnMutex.withLock { block() }
        }.also { turnJob = it }
    }

    fun processUserMessage(text: String, mediaPaths: List<String> = emptyList(), onNotSent: () -> Unit = {}) {
        if (text.isBlank() && mediaPaths.isEmpty()) return
        var started = false
        replaceTurn {
            started = true
            runTurn(text, mediaPaths)
        }.invokeOnCompletion { if (!started) onNotSent() }
    }

    suspend fun stopAndWait() {
        val job = turnJob
        cancelGeneration()
        job?.join()
    }

    fun cancelGeneration() {
        shell.killRunning()
        turnJob?.cancel()
    }

    fun answerApproval(approved: Boolean) {
        approval?.complete(approved)
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    private suspend fun runTurn(text: String, mediaPaths: List<String>) {
        if (!engine.isInitialized()) {
            _state.update { it.copy(notice = context.getString(R.string.load_model_first)) }
            return
        }
        _state.update { it.copy(busy = true, streamingText = "", thinkingText = "", notice = null) }
        turnSources.clear()
        shell.returnToBase()
        workspace.checkpoints.beginTurn()
        try {
            if (_state.value.linkedWorkspace.isBlank() && session.getHistory().size <= 1) linkCurrentProject()
            store.create(currentRow(text))
            record(session.addUserMessage(text, mediaPaths))
            runSteps()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { keepPartial() }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "turn failed", e)
            finish(context.getString(R.string.agent_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            withContext(NonCancellable) { endTurn(text) }
        }
    }

    private fun currentRow(firstText: String): SessionEntity {
        val placeholder = context.getString(R.string.new_session)
        val name = _state.value.sessionName.takeIf { it != placeholder }
            ?: firstText.lineSequence().first().trim().take(TITLE_LENGTH).ifBlank { placeholder }
        _state.update { it.copy(sessionName = name) }
        return SessionEntity(
            sessionId = sessionId,
            displayName = name,
            linkedWorkspace = _state.value.linkedWorkspace,
            workspacePath = projectKey(),
        )
    }

    private suspend fun record(message: ChatMessage) {
        withContext(NonCancellable) { store.save(sessionId, message) }
    }

    private suspend fun finish(text: String) {
        val sources = (turnSources + extractUrls(text)).take(MAX_SOURCES)
        record(session.addAssistantMessage(text, sources = sources))
        _state.update { it.copy(streamingText = "") }
    }

    private suspend fun keepPartial() {
        val partial = _state.value.streamingText.trim()
        val stopped = context.getString(R.string.agent_stopped)
        finish(if (partial.isEmpty()) stopped else "$partial\n\n$stopped")
    }

    private suspend fun endTurn(request: String) {
        workspace.checkpoints.publish()
        store.setMemory(sessionId, workspace.memory.value)
        store.setMessageCount(sessionId, session.messages.value.size)
        if (settings.value.autoCommit) autoCommit(request)
        _state.update {
            it.copy(
                busy = false, isCompressing = false, currentTool = null, runningCommand = null, streamingText = "",
                pendingApproval = null, contextUtilization = session.getContextUtilization(),
            )
        }
    }

    private suspend fun autoCommit(request: String) {
        val project = workspace.project ?: return
        val root = git.findRoot(project)?.canonicalFile ?: return
        val paths = changedFiles.value.mapNotNull { workspace.files.fileFor(it)?.canonicalFile }
            .filter { it.startsWith(root) }
            .map { it.relativeTo(root).path }
        if (paths.isEmpty()) return
        val subject = request.lineSequence().first().trim().take(SUBJECT_LENGTH)
            .ifBlank { context.getString(R.string.commit_default) }
        val outcome = runCatching { git.commit(root, subject, paths) }
            .getOrElse { context.getString(R.string.commit_failed, it.message.orEmpty()) }
        _state.update { it.copy(notice = outcome) }
    }

    fun refreshContext() {
        session.contextWindow = engine.contextTokens
        workspace.resultLimit = session.maxMessageChars
        session.updateTools(tools.describe(), tools.schemas())
        session.setUserInstructions(settings.value.customInstructions)
        session.setWorkspaceContext(projectContext((engine.contextTokens * PROJECT_SHARE).toInt() * CHARS_PER_TOKEN))
        session.recountTokens()
        _state.update { it.copy(contextUtilization = session.getContextUtilization()) }
    }

    private suspend fun runSteps() {
        var lastSignature = ""
        var repeats = 0
        var emptyReplies = 0
        var stale = 0
        val seen = HashSet<String>()
        repeat(MAX_STEPS) {
            refreshContext()
            compressIfNeeded(force = false)
            session.ensureFitsContext(engine.promptBudgetTokens)

            val result = generate()
            val output = result.reply ?: ModelOutput.parse(result.text).let { ModelReply(it.answer, it.thinking) }
            appendThinking(output.thinking)
            if (output.content.isBlank() && output.calls.isEmpty()) {
                if (result.error == null && emptyReplies++ == 0) {
                    record(session.addNote("Your last reply was empty. Answer the user, or call one tool."))
                    return@repeat
                }
                finish(context.getString(R.string.agent_empty, result.error ?: context.getString(R.string.agent_no_text)))
                return
            }
            when (val parsed = interpreter.read(output)) {
                is FunctionCallingInterpreter.ParseResult.TextOnly -> {
                    finish(output.content.trim())
                    return
                }
                is FunctionCallingInterpreter.ParseResult.Malformed -> {
                    record(session.addAssistantMessage(parsed.prose))
                    record(session.addToolResult("", MALFORMED))
                    if (++repeats >= MAX_REPEATS) {
                        finish(context.getString(R.string.agent_repeating))
                        return
                    }
                }
                is FunctionCallingInterpreter.ParseResult.FunctionCallDetected -> {
                    val signature = parsed.calls.joinToString(";") { "${it.name}(${it.arguments})" }
                    repeats = if (signature == lastSignature) repeats + 1 else 0
                    lastSignature = signature
                    record(session.addAssistantMessage(parsed.prose, parsed.calls))
                    _state.update { it.copy(streamingText = "") }
                    if (repeats >= MAX_REPEATS) {
                        finish(context.getString(R.string.agent_repeating))
                        return
                    }
                    val fresh = parsed.calls.count { runCall(it, seen) }
                    stale = if (fresh == 0) stale + 1 else 0
                    if (stale >= MAX_STALE) {
                        finish(context.getString(R.string.agent_repeating))
                        return
                    }
                }
            }
        }
        finish(context.getString(R.string.agent_step_limit, MAX_STEPS))
    }

    private suspend fun generate(): LlamaEngine.GenerationResult {
        _state.update { it.copy(streamingText = "") }
        val partial = StringBuilder()
        val earlierThinking = _state.value.thinkingText
        var lastEmit = 0L
        var structured = false
        return engine.generate(
            prompt = session.buildPrompt(),
            mediaPaths = session.collectMediaPaths(),
            keepHeadTokens = session.systemTokenCount(),
            onPartial = { reply ->
                structured = true
                showProgress(reply.content, reply.calls.lastOrNull()?.name, joinThinking(earlierThinking, reply.thinking))
            },
        ) { piece ->
            if (structured) return@generate
            partial.append(piece)
            val now = System.currentTimeMillis()
            if (now - lastEmit >= STREAM_INTERVAL_MS) {
                lastEmit = now
                val output = ModelOutput.parse(partial.toString())
                showProgress(output.answer, null, joinThinking(earlierThinking, output.thinking))
            }
        }.also { _state.update { it.copy(thinkingText = earlierThinking, currentTool = null) } }
    }

    private fun showProgress(text: String, tool: String?, thinking: String) = _state.update {
        it.copy(
            streamingText = interpreter.visiblePart(text), currentTool = tool ?: interpreter.pendingTool(text), thinkingText = thinking,
        )
    }

    private fun joinThinking(earlier: String, text: String): String = when {
        text.isBlank() -> earlier
        earlier.isBlank() -> text
        else -> "$earlier\n\n$text"
    }.takeLast(MAX_THINKING)

    private fun appendThinking(text: String) = _state.update { it.copy(thinkingText = joinThinking(it.thinkingText, text)) }

    private suspend fun runCall(call: FunctionCall, seen: MutableSet<String>): Boolean {
        currentCoroutineContext().ensureActive()
        val args = ToolRegistry.parseArgs(call.arguments)
        val resolved = args?.let { tools.resolve(call.name, it) }
        val label = args?.let { describe(it) }.orEmpty()
        _state.update { it.copy(currentTool = resolved?.tool?.name ?: call.name, runningCommand = label.ifBlank { null }) }
        appendThinking("▸ ${call.name} $label".trim())
        val started = System.currentTimeMillis()
        val result = when {
            args == null -> ToolResult.Error("The arguments are not valid JSON")
            resolved == null -> ToolResult.Error("Unknown tool \"${call.name}\". Available: ${tools.names().joinToString()}")
            else -> reviewAndRun(resolved)
        }
        val text = when (result) {
            is ToolResult.Success -> result.output
            is ToolResult.Error -> "Error: ${result.message}"
        }
        val fresh = seen.add("${call.name} ${args?.toSortedMap() ?: call.arguments} $text")
        record(session.addToolResult(call.id, if (fresh) text else "$text\n$ALREADY_DONE"))
        store.setMemory(sessionId, workspace.memory.value)
        store.saveToolLog(
            ToolLogEntity(
                sessionId = sessionId, toolName = call.name, argumentsJson = call.arguments.take(MAX_LOG),
                resultText = text.take(MAX_LOG), durationMs = System.currentTimeMillis() - started,
                success = result is ToolResult.Success,
            ),
        )
        if (resolved?.tool?.name == WEB && result is ToolResult.Success) collectSources(resolved.args, result.output)
        appendThinking(text.take(MAX_SHOWN_RESULT))
        _state.update { it.copy(currentTool = null, runningCommand = null) }
        return fresh
    }

    private suspend fun reviewAndRun(call: ToolRegistry.Call): ToolResult {
        val request = try {
            call.tool.review(call.args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ToolResult.Error("${call.tool.name} could not be checked: ${e.message}")
        }
        if (request != null && (request.mandatory || settings.value.askBeforeEdits) && !askUser(request)) {
            return ToolResult.Error("The user declined this. Do not try it again; ask what they want instead.")
        }
        return tools.execute(call)
    }

    private suspend fun askUser(request: ApprovalRequest): Boolean {
        val answer = CompletableDeferred<Boolean>()
        approval = answer
        _state.update { it.copy(pendingApproval = request) }
        return try {
            answer.await()
        } finally {
            approval = null
            _state.update { it.copy(pendingApproval = null) }
        }
    }

    private fun describe(args: ToolArgs): String =
        args.word("command", "filePath", "query", "repoUrl", "tool", "action", "connector", "goal").orEmpty().take(MAX_LABEL)

    private fun extractUrls(text: String): List<String> =
        urlPattern.findAll(text).map { it.value.trimEnd('.', ',', ';', ':') }.distinct().toList()

    private fun collectSources(args: ToolArgs, output: String) {
        val query = args.word("query", "url").orEmpty()
        if (query.startsWith("http")) turnSources += query
        else readPagePattern.findAll(output).forEach { turnSources += it.groupValues[1] }
    }

    private suspend fun compressIfNeeded(force: Boolean): Boolean {
        val budget = engine.promptBudgetTokens
        val used = session.promptTokens()
        if (!force && used < budget * COMPRESS_AT) return false
        val keep = if (force) 0 else (budget * KEEP_SHARE).toInt()
        val requestChars = ((budget - SUMMARY_TOKENS) * CHARS_PER_TOKEN * 3 / 4).coerceAtLeast(2_000)
        val prep = compressor.prepareCompression(session.getHistory(), keep, requestChars)
        if (prep.toSummarize.isEmpty()) return false
        val utilization = session.getContextUtilization()
        _state.update { it.copy(busy = true, isCompressing = true) }
        try {
            val prompt = session.render(listOf("system", "user"), listOf(ContextCompressor.INSTRUCTIONS, prep.request), think = false)
            val reply = engine.generate(prompt, maxTokens = SUMMARY_TOKENS)
            val result = compressor.applyCompression(ModelOutput.parse(reply.text).answer, prep)
            session.replaceHistory(result.retainedMessages)
            session.recountTokens()
            store.saveSnapshot(
                compressor.buildSnapshotEntity(sessionId, result, prep, session.promptTokens(), utilization),
            )
        } finally {
            _state.update { it.copy(isCompressing = false, contextUtilization = session.getContextUtilization()) }
        }
        return true
    }

    fun compressNow() {
        if (_state.value.busy) return
        replaceTurn {
            if (!engine.isInitialized()) {
                _state.update { it.copy(notice = context.getString(R.string.load_model_first)) }
                return@replaceTurn
            }
            try {
                refreshContext()
                if (!compressIfNeeded(force = true)) _state.update { it.copy(notice = context.getString(R.string.nothing_to_compress)) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    suspend fun changes(): List<DiffHunk> = withContext(Dispatchers.IO) { workspace.checkpoints.diffs() }

    fun undoLastTurn() {
        if (_state.value.busy) return
        replaceTurn {
            workspace.checkpoints.undo().fold(
                onSuccess = { files ->
                    if (files.isEmpty()) return@fold
                    record(session.addNote("The user undid your last file changes: ${files.joinToString()} are back to how they were."))
                    _state.update { it.copy(notice = context.resources.getQuantityString(R.plurals.files_restored, files.size, files.size)) }
                },
                onFailure = { error -> _state.update { it.copy(notice = context.getString(R.string.undo_failed, error.message.orEmpty())) } },
            )
        }
    }

    fun resumeLatest() {
        replaceTurn { store.latest()?.let { open(it) } }
    }

    fun switchToSession(id: String) {
        if (id == sessionId) return
        replaceTurn { store.find(id)?.let { open(it) } }
    }

    private suspend fun open(row: SessionEntity) {
        val loaded = store.load(row.sessionId)
        useSession(row.sessionId)
        workspace.checkpoints.beginTurn()
        workspace.memory.value = TaskMemory.decode(row.taskMemory)
        session.restore(
            loaded.messages,
            loaded.summary?.let { compressor.summaryMessage(it, 0) },
            loaded.coveredUntil,
        )
        store.setActive(row.sessionId, true)
        _state.update {
            it.copy(
                sessionName = row.displayName, linkedWorkspace = row.linkedWorkspace, thinkingText = "",
                streamingText = "", notice = null, contextUtilization = session.getContextUtilization(),
            )
        }
        if (row.workspacePath != projectKey() && !openProject(row.workspacePath)) {
            _state.update { it.copy(notice = context.getString(R.string.project_missing, row.linkedWorkspace)) }
        }
    }

    fun startNewSession() {
        replaceTurn { resetToNew() }
    }

    private fun resetToNew() {
        useSession(newId())
        session.reset()
        workspace.memory.value = TaskMemory()
        workspace.checkpoints.beginTurn()
        _state.update {
            AgentState(sessionId = it.sessionId, sessionName = context.getString(R.string.new_session))
        }
        linkCurrentProject()
    }

    fun renameSession(id: String, name: String) {
        if (name.isBlank()) return
        if (id == sessionId) _state.update { it.copy(sessionName = name.trim()) }
        scope.launch { store.rename(id, name.trim()) }
    }

    fun closeSession(id: String) = leave(id) { store.setActive(id, false) }

    fun deleteSession(id: String) = leave(id) { store.delete(id) }

    private fun leave(id: String, action: suspend () -> Unit) {
        if (id != sessionId) {
            scope.launch { action() }
            return
        }
        replaceTurn {
            action()
            val next = store.latest()
            if (next != null) open(next) else resetToNew()
        }
    }

    fun clearContext() {
        replaceTurn {
            store.clear(sessionId)
            session.reset()
            workspace.memory.value = TaskMemory()
            workspace.checkpoints.beginTurn()
            _state.update {
                it.copy(streamingText = "", thinkingText = "", contextUtilization = session.getContextUtilization())
            }
        }
    }

    private fun linkCurrentProject() {
        _state.update { it.copy(linkedWorkspace = projectName()) }
    }

    fun onProjectChanged() {
        linkCurrentProject()
        scope.launch {
            store.setWorkspace(sessionId, _state.value.linkedWorkspace, projectKey())
        }
    }

    private companion object {
        const val TAG = "AgentLoop"
        const val WEB = "execute_web_research"
        const val MAX_STEPS = 40
        const val MIN_NOTICE = 12
        const val MAX_REPEATS = 2
        const val MAX_STALE = 3
        const val STREAM_INTERVAL_MS = 50L
        const val COMPRESS_AT = 0.8f
        const val KEEP_SHARE = 0.35f
        const val PROJECT_SHARE = 0.12f
        const val SUMMARY_TOKENS = 700
        const val CHARS_PER_TOKEN = 3
        const val MAX_THINKING = 24_000
        const val MAX_SHOWN_RESULT = 1_200
        const val MAX_LOG = 20_000
        const val MAX_LABEL = 160
        const val MAX_SOURCES = 8
        const val TITLE_LENGTH = 48
        const val SUBJECT_LENGTH = 72
        const val MALFORMED =
            "Error: the tool call was cut off or is not valid JSON, so nothing was run. Send it again as one JSON object. " +
                "Escape quotes and newlines, and split very large files into several smaller edits."
        const val ALREADY_DONE =
            "(You already made this exact call and got this same result. Use it, try something different, or answer the user.)"
        val urlPattern = Regex("""https?://(?!localhost|127\.|10\.|192\.168\.)[^\s<>"'`*)\]]+""")
        val readPagePattern = Regex("""###[^\n(]*\((https?://[^)\s]+)\)""")
    }
}
