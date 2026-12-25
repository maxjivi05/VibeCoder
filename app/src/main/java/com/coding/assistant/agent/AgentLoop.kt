package com.coding.assistant.agent

import android.content.Context
import android.util.Log
import com.coding.assistant.AppSettings
import com.coding.assistant.R
import com.coding.assistant.agent.tools.CreateMedia
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.FunctionCall
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.ai.ModelOutput
import com.coding.assistant.ai.ModelReply
import com.coding.assistant.db.ContextSnapshotEntity
import com.coding.assistant.db.SessionEntity
import com.coding.assistant.db.ToolLogEntity
import com.coding.assistant.logs.KnownReports
import com.coding.assistant.logs.LogReader
import com.coding.assistant.logs.LogResearch
import com.coding.assistant.media.MediaStudio
import com.coding.assistant.schedule.ScheduledTask
import com.coding.assistant.skills.SkillSet
import com.coding.assistant.skills.SkillSets
import com.coding.assistant.skills.SkillStore
import com.coding.assistant.workspace.GitService
import java.io.File
import java.util.concurrent.ConcurrentHashMap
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class AgentState(
    val busy: Boolean = false,
    val isCompressing: Boolean = false,
    val currentTool: String? = null,
    val runningCommand: String? = null,
    val writing: Pair<String, Int>? = null,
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
    researchDir: File,
    private val skills: SkillStore,
    private val skillSets: SkillSets,
    private val isPrivate: (connector: String) -> Boolean,
    private val media: MediaStudio,
    private val logs: LogReader,
    reports: KnownReports,
) {
    private val compressor = ContextCompressor(CompactionTiming { engine.perf.value.prefillTps }, workspace::unreadBeside)
    private val power = SparePower(context)
    private val aside = Aside(session, engine::promptBudgetTokens, ::generateQuietly)
    private val research = Research(researchDir, aside, { showSide(WEB, it) }) { query ->
        val call = tools.resolve(WEB, mapOf("query" to query, "deep" to true)) ?: return@Research ToolResult.Error("No web access")
        tools.execute(call).also { if (it is ToolResult.Success) collectSources(call.args, it.output) }
    }
    private val logResearch = LogResearch(aside, reports) { showSide(WEB, it) }
    val chooser = SkillChooser(
        aside, { if (unattended) emptyList() else skillSets.entries.value.filter { it.installed == null && it.canDownload }.map { it.set } },
        { wanted -> suggestSet { it.id == wanted.id } },
    ) { skills.enabled }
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

    @Volatile private var sawPrivateData = false
    @Volatile private var unattended = false
    @Volatile private var homeProject = ""
    @Volatile private var homeMissing = false
    @Volatile private var failure: String? = null
    @Volatile private var effort = Effort.MEDIUM
    @Volatile private var turnJob: Job? = null
    @Volatile private var approval: CompletableDeferred<Boolean>? = null
    private val turnSources = LinkedHashSet<String>()
    private val longPages = ArrayList<Pair<ChatMessage, String>>()

    init {
        session.taskState = {
            listOf(workspace.memory.value.render(), chooser.reminder(), research.index()).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        session.notices = listOf(
            R.string.agent_repeating, R.string.agent_step_limit, R.string.agent_failed, R.string.agent_empty,
        ).map { context.resources.getText(it).toString().substringBefore('%').trim() }.filter { it.length >= MIN_NOTICE }
        session.stoppedMark = context.getString(R.string.agent_stopped)
        useSession(newId())
    }

    private fun newId() = "session_${System.currentTimeMillis()}"

    private fun useSession(id: String) {
        shell.sessionTag = id
        research.use(id)
        chooser.reset()
        sawPrivateData = false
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
            unattended = false
            effort = settings.value.effort
            runTurn(text, mediaPaths)
        }.invokeOnCompletion { if (!started) onNotSent() }
    }

    inner class ScheduledRun(private val task: ScheduledTask) {
        private val previousSession = sessionId
        private val previousProject = projectKey()
        @Volatile var session = ""
            private set
        @Volatile var failure: String? = null
            private set

        private val job = replaceTurn {
            if (!enterProject(task.project)) {
                failure = context.getString(R.string.project_missing, task.project.trimEnd('/').substringAfterLast('/'))
                enterProject(previousProject)
                return@replaceTurn
            }
            resetToNew()
            _state.update { it.copy(sessionName = task.name) }
            session = sessionId
            unattended = true
            effort = task.effort
            failure = runTurn(task.prompt, emptyList())
        }

        suspend fun await() {
            job.join()
            if (job.isCancelled) failure = context.getString(R.string.schedule_stopped)
        }

        fun cancel() = job.cancel()

        fun goBack() {
            if (job.isCancelled || sessionId != session) return
            replaceTurn {
                val row = store.find(previousSession)
                if (row != null) open(row)
                else if (enterProject(previousProject)) resetToNew()
            }
        }
    }

    private suspend fun enterProject(key: String): Boolean {
        homeProject = key
        return key == projectKey() || openProject(key)
    }

    suspend fun stopAndWait(exiting: Boolean = false) {
        leaving = exiting
        val job = turnJob
        cancelGeneration()
        job?.join()
        leaving = false
    }

    fun cancelGeneration() {
        shell.killRunning()
        turnJob?.cancel()
    }

    fun answerApproval(id: Long, approved: Boolean) {
        if (_state.value.pendingApproval?.id == id) approval?.complete(approved)
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    private suspend fun runTurn(text: String, mediaPaths: List<String>): String? {
        failure = null
        if (!engine.isInitialized()) {
            return context.getString(R.string.load_model_first).also { reason -> _state.update { it.copy(notice = reason) } }
        }
        return turn(text, mediaPaths) {
            if (runSteps(text) && workspace.memory.value.agentSteps.none { it.open }) research.delete(sessionId)
        }
    }

    private suspend fun turn(text: String, mediaPaths: List<String>, work: suspend () -> Unit): String? {
        failure = null
        _state.update { it.copy(busy = true, streamingText = "", thinkingText = "", notice = null) }
        turnSources.clear()
        longPages.clear()
        shell.returnToBase()
        workspace.checkpoints.beginTurn()
        workspace.memory.update { it.beginTurn() }
        try {
            if (_state.value.linkedWorkspace.isBlank() && session.getHistory().size <= 1) linkCurrentProject()
            store.create(currentRow(text))
            record(session.addUserMessage(text, mediaPaths))
            work()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { keepPartial() }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "turn failed", e)
            giveUp(context.getString(R.string.agent_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            withContext(NonCancellable) { endTurn(text) }
        }
        if (!unattended) tidyWhileIdle()
        return failure
    }

    @Volatile private var leaving = false
    @Volatile private var continueIn: String? = null
    private val failedMedia: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var mainModel: String? = null

    private suspend fun giveUp(reason: String): Boolean {
        failure = reason
        finish(reason)
        return false
    }

    private fun tidyWhileIdle() {
        val finished = turnJob
        scope.launch {
            delay(IDLE_MS)
            if (turnJob !== finished || _state.value.busy || !engine.isInitialized() || !power.canSpare()) return@launch
            replaceTurn {
                try {
                    refreshContext()
                    compressIfNeeded(force = false, idle = true)
                } finally {
                    _state.update { it.copy(busy = false) }
                }
            }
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
            workspacePath = homeProject,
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
        workspace.memory.update { memory ->
            memory.copy(steps = memory.steps.filterNot { it.status == TaskStep.ACTIVE && (it.kind == TaskKind.CHECK || it.kind == TaskKind.RESEARCH) })
        }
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

    private suspend fun generateQuietly(prompt: String, maxTokens: Int): String =
        engine.generate(prompt, session.collectMediaPaths(), session.systemTokenCount(), maxTokens).text

    private fun showSide(tool: String, detail: String = "") {
        _state.update { it.copy(currentTool = tool, runningCommand = detail.ifBlank { null }) }
        appendThinking("▸ $tool $detail".trim())
    }

    suspend fun reportsFor(review: String): String? {
        val pack = logs.packIn(review)?.takeIf { !sawPrivateData } ?: return null
        return logResearch.look(pack, session.getHistory().lastOrNull { it.role == MessageRole.USER }?.content.orEmpty(), review)?.text
    }

    private suspend fun lookUpLog(request: String): String? {
        val pasted = session.getHistory().lastOrNull { LogReader.TITLE in it.content && it.role != MessageRole.USER }?.content?.takeIf { LogReader.TITLE !in request }
        val pack = logs.packFor(pasted ?: request) ?: return listOfNotNull(logs.packMentioned(request)?.let { logResearch.facts(it, request) }, research.begin(effort, request)).joinToString("\n\n").ifEmpty { null }
        val asked = session.getHistory().filter { it.role == MessageRole.USER }.map { it.content }
        val earlier = asked.dropLast(1).lastOrNull { logs.packMentioned(it) != null }.orEmpty()
        val answer = logResearch.look(pack, request, pasted ?: request, earlier) ?: return null
        val more = if (answer.searchWeb) research.begin(effort, request) else null
        return listOfNotNull(answer.text, more).joinToString("\n\n")
    }

    suspend fun suggestSet(fits: (SkillSet) -> Boolean): Boolean {
        if (unattended) return false
        _state.update { it.copy(currentTool = null, runningCommand = null) }
        return skillSets.suggest(fits)
    }

    private suspend fun logGuides(request: String): List<String> {
        val pasted = withContext(Dispatchers.IO) { logs.reviewPasted(request, logRoom, context.cacheDir) } ?: return logs.skillsFor(request)
        note(pasted.text)
        return pasted.pack?.skills ?: listOf(LogReader.GENERAL)
    }

    val logRoom: Int get() = if (!engine.knowsContext) LOG_USUAL else (engine.contextTokens * LOG_SHARE).toInt().coerceIn(LOG_LEAST, LOG_MOST)

    private suspend fun note(text: String) {
        appendThinking(text.take(MAX_SHOWN_RESULT))
        record(session.addNote(text))
        _state.update { it.copy(currentTool = null, runningCommand = null) }
    }

    private suspend fun lookUp(problem: String): String? = if (sawPrivateData) null else research.followUp(effort, problem)

    private suspend fun withResearch(problem: String): String =
        listOfNotNull(problem, lookUp(problem)).joinToString("\n\n")

    private suspend fun runSteps(request: String, resumed: Boolean = false): Boolean {
        val quality = QualityCheck(workspace, effort, aside, request, ::reviews) {
            workspace.memory.update { it.with(TaskStep(CHECK, TaskStep.ACTIVE, TaskKind.CHECK)) }
            showSide(CHECK)
        }
        val unmade = HashSet<String>()
        var lastSignature = ""
        var repeats = 0
        var emptyReplies = 0
        var stale = 0
        val seen = SeenResults(workspace)
        val rereads = RereadGuard(workspace)
        refreshContext()
        compressIfNeeded(force = false)
        val wanted = if (resumed) null else MediaIntent.only(request)?.let { judged(it, request) }?.takeIf { it in media.kinds }
        if (!resumed && wanted == null) suggestSet { it.isMentioned(request) || logs.isPasted(it, request) }
        val earlier = session.getHistory().size
        val guides = if (resumed || wanted != null) emptyList() else logGuides(request)
        val sharedLog = LogReader.TITLE in request || session.getHistory().drop(earlier).any { LogReader.TITLE in it.content }
        val inRepository = workspace.project?.let { File(it, ".git").exists() } == true
        val pace = StepLimit(workspace, StepLimit.LOG_READS.takeIf { sharedLog && !inRepository })
        val smallTalk = resumed || wanted == null && guides.isEmpty() && aside.isSmallTalk(request)
        var reminded = resumed
        if (!smallTalk && wanted == null) {
            showSide(SKILL)
            if (guides.isEmpty()) chooser.choose(effort.skills)?.let { note(it) } else chooser.require(guides)?.let { note(it) }
        }
        val researches = !smallTalk && !sawPrivateData && (wanted == null || MediaIntent.needsFacts(wanted, request))
        if (researches) workspace.memory.update { it.with(TaskStep(WEB, TaskStep.ACTIVE, TaskKind.RESEARCH)) }
        val found = if (!researches) null else if (guides.isEmpty()) research.begin(effort, request) else lookUpLog(request)
        workspace.memory.update { if (found == null) it.without(TaskKind.RESEARCH) else it.mark(TaskKind.RESEARCH, TaskStep.DONE) }
        if (found != null) note(found)
        if (wanted != null) return createOnly(wanted, request)
        while (pace.next()) {
            refreshContext()
            if (compressIfNeeded(force = false)) {
                seen.clear()
                rereads.afterCompression()
            }
            session.ensureFitsContext(engine.promptBudgetTokens)

            val result = if (pace.mustAnswer) generate(StepLimit.ANSWER_NOW, StepLimit.ANSWER_START) else generate()
            val output = result.reply ?: ModelOutput.parse(result.text).let { ModelReply(it.answer, it.thinking) }
            appendThinking(output.thinking)
            if (output.content.isBlank() && output.calls.isEmpty()) {
                if (result.error == null && emptyReplies++ == 0) {
                    record(session.addNote("Your last reply was empty. Answer the user, or call one tool."))
                    continue
                }
                return giveUp(context.getString(R.string.agent_empty, result.error ?: context.getString(R.string.agent_no_text)))
            }
            when (val parsed = interpreter.read(output)) {
                is FunctionCallingInterpreter.ParseResult.TextOnly -> {
                    finish(output.content.trim())
                    val more = pace.reasonToGoOn(output.content, result.cutOff)
                        ?: forgottenMedia(request).takeIf { !reminded }?.also { reminded = true }
                        ?: createOpenMedia(unmade)
                        ?: quality.beforeFinish(output.content, found != null)?.let { withResearch(it) }
                        ?: return !output.content.trimEnd().endsWith('?').also { closeCheck(quality.checked) }
                    note(more)
                }
                is FunctionCallingInterpreter.ParseResult.Malformed -> {
                    record(session.addAssistantMessage(parsed.prose))
                    record(session.addToolResult("", MALFORMED))
                    if (++repeats >= MAX_REPEATS) return giveUp(context.getString(R.string.agent_repeating))
                }
                is FunctionCallingInterpreter.ParseResult.FunctionCallDetected -> {
                    val signature = parsed.calls.joinToString(";") { "${it.name}(${it.arguments})" }
                    repeats = if (signature == lastSignature) repeats + 1 else 0
                    lastSignature = signature
                    record(session.addAssistantMessage(parsed.prose, parsed.calls))
                    _state.update { it.copy(streamingText = "") }
                    if (repeats < MAX_REPEATS) {
                        val fresh = parsed.calls.count { runCall(it, seen, rereads) }
                        planCheck()
                        stale = if (fresh == 0) stale + 1 else 0
                        condensePages()
                        parsed.calls.forEach { quality.afterCall(it.name) }
                        quality.alongTheWay()?.let { note(withResearch(it)) } ?: pace.enoughGathered()?.let { note(it) }
                    }
                    if (repeats >= MAX_REPEATS || stale >= MAX_STALE) {
                        val wayOut = pace.wayOut() ?: return giveUp(context.getString(R.string.agent_repeating))
                        val problem = session.getHistory().lastOrNull { it.role == MessageRole.TOOL }?.content.orEmpty().take(MAX_PROBLEM)
                        compressIfNeeded(force = true)
                        seen.clear()
                        rereads.afterCompression()
                        note(listOfNotNull(wayOut, lookUp(problem)).joinToString("\n\n"))
                        repeats = 0
                        stale = 0
                    }
                }
            }
        }
        return giveUp(context.getString(R.string.agent_step_limit, pace.taken))
    }

    private fun reviews(): Int = if (workspace.memory.value.checks(effort.reviews > 0)) maxOf(effort.reviews, 1) else 0

    private fun forgottenMedia(request: String): String? {
        val kind = MediaIntent.of(request)?.takeIf { it in media.kinds } ?: return null
        return if (workspace.memory.value.steps.any { it.kind == TaskKind.MEDIA }) null else MediaIntent.reminder(CreateMedia.nameOf(kind).replace('_', ' '))
    }

    private fun planCheck() {
        val memory = workspace.memory.value
        val worthIt = memory.agentSteps.isNotEmpty() || memory.openMedia.isNotEmpty() || workspace.checkpoints.diffs().isNotEmpty()
        if (reviews() > 0 && worthIt && memory.steps.none { it.kind == TaskKind.CHECK }) {
            workspace.memory.update { it.with(TaskStep(CHECK, kind = TaskKind.CHECK)) }
        }
    }

    private fun closeCheck(checked: Boolean) =
        workspace.memory.update { if (checked) it.mark(TaskKind.CHECK, TaskStep.DONE) else it.without(TaskKind.CHECK) }

    private fun missingModel(step: TaskStep): Boolean = step.media?.let { media.choose(it) } == null

    private suspend fun createOpenMedia(unmade: MutableSet<String>): String? {
        val (blocked, ready) = workspace.memory.value.openMedia.filter { it.key !in unmade }.partition(::missingModel)
        if (blocked.isNotEmpty()) {
            unmade += blocked.map { it.key }
            continueWhenReady()
        }
        if (ready.isEmpty()) return null
        val problems = makeMedia(ready)
        unmade += problems.keys
        return reviewOf(ready, problems)
    }

    private suspend fun judged(kind: MediaKind, request: String): MediaKind =
        if (MediaIntent.needsJudging(request)) MediaIntent.soundKind(aside.ask(MediaIntent.soundQuestion(request), "", LABEL_TOKENS)) else kind

    private suspend fun withLanguage(step: TaskStep): TaskStep {
        val request = step.media ?: return step
        if (request.kind != MediaKind.SPEECH || request.language.isNotBlank()) return step
        val code = MediaIntent.code(aside.ask(MediaIntent.languageOf(request.prompt), "", LABEL_TOKENS))
        return step.copy(media = request.copy(language = code))
    }

    private suspend fun createOnly(kind: MediaKind, request: String): Boolean {
        refreshContext()
        compressIfNeeded(force = false)
        showSide(MEDIA)
        val prompt = MediaIntent.quotedWords(request)?.takeIf { kind == MediaKind.SPEECH }
            ?: MediaIntent.clean(kind, aside.ask(MediaIntent.question(kind, request), "", if (kind == MediaKind.SPEECH) SPEECH_TOKENS else PROMPT_TOKENS))
        val lyrics = if (kind == MediaKind.MUSIC && MediaIntent.sings(request)) aside.ask(MediaIntent.lyricsQuestion(request), "", PROMPT_TOKENS).substringBefore("```").trim() else ""
        val step = MediaIntent.request(kind, request, prompt, lyrics).let { TaskStep(it.path, kind = TaskKind.MEDIA, media = it) }
        workspace.memory.update { it.with(step) }
        if (missingModel(step)) {
            continueWhenReady()
            finish(context.getString(if (step.media?.let { media.recommended(it) } == null) R.string.media_cannot else R.string.media_needs_model))
            return true
        }
        val problem = makeMedia(listOf(step)).values.firstOrNull() ?: return true
        return giveUp(context.getString(R.string.media_failed, problem))
    }

    private fun reviewOf(steps: List<TaskStep>, problems: Map<String, String>): String? {
        val made = steps.filter { it.key !in problems }.mapNotNull { it.media?.path }
        val hasOtherWork = workspace.memory.value.files.keys.any { path -> MediaKind.entries.none { path.endsWith(".${it.extension}") } }
        if (problems.isEmpty() && !hasOtherWork) return null
        return listOfNotNull(
            made.takeIf { it.isNotEmpty() }?.let { "The app created these files: ${it.joinToString()}. Check that the project uses them with exactly these paths." },
            problems.values.takeIf { it.isNotEmpty() }?.let { "These files could not be created: ${it.joinToString("; ")}. Tell the user, and make sure the project still works without them." },
            "Fix only what is needed, then finish with a short answer.",
        ).joinToString("\n")
    }

    private fun continueWhenReady() {
        if (engine.isInitialized()) mainModel = engine.currentModelPath
        continueIn = sessionId
    }

    fun waitForModels() = continueWhenReady()

    fun continueIfReady(title: String) {
        if (continueIn != sessionId || _state.value.busy) return
        if (workspace.memory.value.openMedia.none { it.key !in failedMedia && !missingModel(it) }) return
        finishMedia(title)
    }

    private suspend fun makeMedia(steps: List<TaskStep>): Map<String, String> {
        if (steps.isEmpty()) return emptyMap()
        val chatModel = if (engine.isInitialized()) engine.currentModelPath else mainModel?.takeIf { File(it).isFile }
        mainModel = null
        val problems = LinkedHashMap<String, String>()
        val made = ArrayList<String>()
        try {
            val ready = if (engine.isInitialized()) steps.map { withLanguage(it) } else steps
            if (engine.isInitialized()) engine.release()
            for (step in ready.sortedBy { it.media?.kind }) {
                val request = step.media ?: continue
                showSide(MEDIA, request.path)
                workspace.memory.update { it.mark(step, TaskStep.ACTIVE) }
                try {
                    val file = media.create(request)
                    try {
                        workspace.writeBytes(request.path, withContext(Dispatchers.IO) { file.readBytes() }).getOrThrow()
                    } finally {
                        file.delete()
                    }
                    workspace.memory.update { it.mark(step, TaskStep.DONE) }
                    failedMedia -= step.key
                    made += MediaIntent.shown(request)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "media failed", e)
                    workspace.memory.update { it.mark(step, TaskStep.PENDING) }
                    problems[step.key] = "${request.path} (${e.message})"
                    failedMedia += step.key
                }
            }
        } finally {
            withContext(NonCancellable) {
                workspace.memory.update { memory -> memory.openMedia.fold(memory) { now, step -> now.mark(step, TaskStep.PENDING) } }
                store.setMemory(sessionId, workspace.memory.value)
                if (made.isNotEmpty()) finish(made.joinToString("\n"))
                _state.update { it.copy(currentTool = null, runningCommand = null) }
                if (chatModel != null && !leaving) engine.switchModel(chatModel).getOrThrow()
            }
        }
        return problems
    }

    fun createNow(request: MediaRequest, title: String) = mediaTurn(title) { addMedia(request) }

    fun finishMedia(title: String) = mediaTurn(title) {}

    fun addMedia(request: MediaRequest) = changeTasks { it.with(TaskStep(request.path, kind = TaskKind.MEDIA, media = request)) }

    private fun mediaTurn(title: String, prepare: () -> Unit) {
        continueIn = null
        replaceTurn {
            unattended = false
            effort = settings.value.effort
            turn(title, emptyList()) {
                prepare()
                val open = workspace.memory.value.openMedia.filterNot(::missingModel)
                val problems = makeMedia(open)
                if (workspace.memory.value.openMedia.any(::missingModel)) continueWhenReady()
                val review = reviewOf(open, problems)
                if (review != null && engine.isInitialized()) {
                    note(review)
                    runSteps(title, resumed = true)
                } else if (problems.isNotEmpty()) {
                    giveUp(context.getString(R.string.media_failed, problems.values.joinToString("\n")))
                }
            }
        }
    }

    fun changeTasks(change: (TaskMemory) -> TaskMemory) {
        workspace.memory.update(change)
        scope.launch { store.setMemory(sessionId, workspace.memory.value) }
    }

    fun addCheck() = changeTasks { it.with(TaskStep(CHECK, kind = TaskKind.CHECK)).copy(check = true) }

    private fun overResearched(call: ToolRegistry.Call): String? =
        if (call.tool.name == WEB) research.refusal(effort) else null

    private suspend fun condensePages() {
        val pages = longPages.toList()
        longPages.clear()
        for ((message, question) in pages) {
            session.shortenResult(message, research.condense(question, message.content, inChat = true))
        }
        if (pages.isNotEmpty()) session.recountTokens()
    }

    private suspend fun generate(note: String = "", start: String = ""): LlamaEngine.GenerationResult {
        _state.update { it.copy(streamingText = "") }
        val partial = StringBuilder(start)
        val earlierThinking = _state.value.thinkingText
        var lastEmit = 0L
        var structured = false
        return engine.generate(
            prompt = session.buildPrompt(note, think = start.isEmpty(), replyStart = start),
            mediaPaths = session.collectMediaPaths(),
            keepHeadTokens = session.systemTokenCount(),
            onPartial = { reply ->
                structured = true
                val call = reply.calls.lastOrNull()
                showProgress(start + reply.content, call?.name, joinThinking(earlierThinking, reply.thinking))
                _state.update { it.copy(writing = call?.takeIf { it.name == CutOffWrite.TOOL }?.let { CutOffWrite.progress(it.arguments) }) }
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
        }.let { StepLimit.withStart(it, start) }
            .also { _state.update { it.copy(thinkingText = earlierThinking, currentTool = null, writing = null) } }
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

    private suspend fun runCall(call: FunctionCall, seen: SeenResults, rereads: RereadGuard): Boolean {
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
            else -> (rereads.refusal(resolved) ?: overResearched(resolved))?.let { ToolResult.Error(it) } ?: reviewAndRun(resolved)
        }
        val text = when (result) {
            is ToolResult.Success -> result.output
            is ToolResult.Error -> "Error: ${result.message}"
        }.let(git::redact)
        val repeat = seen.check(call.name, args?.toSortedMap()?.toString() ?: call.arguments, text)
        val fresh = repeat == null
        val message = session.addToolResult(call.id, if (fresh) text else "$text\n$repeat")
        record(message)
        if (resolved?.tool?.name == WEB && result is ToolResult.Success && fresh && text.length > Research.WORTH_CONDENSING) {
            longPages += message to label
        }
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
        val outgoing = if (request == null && sawPrivateData && RiskPolicy.sendsOut(call.tool.name, call.args)) {
            ApprovalRequest(ApprovalRequest.Kind.ONLINE, call.args.word("query", "command").orEmpty())
        } else null
        if (outgoing != null && !askUser(outgoing)) return ToolResult.Error(DECLINED)
        if (request != null && (request.mandatory || settings.value.askBeforeEdits) && !askUser(request)) {
            return ToolResult.Error(DECLINED)
        }
        if (call.tool.name == CONNECTOR && isPrivate(call.args.word("connector").orEmpty())) sawPrivateData = true
        return tools.execute(call)
    }

    private suspend fun askUser(request: ApprovalRequest): Boolean {
        val answer = CompletableDeferred<Boolean>()
        approval = answer
        _state.update { it.copy(pendingApproval = request) }
        return try {
            if (unattended) withTimeoutOrNull(UNATTENDED_WAIT_MS) { answer.await() } ?: false else answer.await()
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

    private suspend fun compressIfNeeded(force: Boolean, idle: Boolean = false): Boolean {
        val utilization = session.getContextUtilization()
        try {
            val outcome = compressor.compact(
                session, engine.promptBudgetTokens, force, workspace.memory.value.doneSteps, idle,
                onSummarise = { _state.update { it.copy(busy = true, isCompressing = true) } },
                generate = ::generateQuietly,
            ) ?: return false
            outcome.result?.let {
                store.saveSnapshot(
                    ContextSnapshotEntity(
                        sessionId = sessionId, compressedSummary = it.savedSummary, messagesEvicted = it.evictedCount,
                        tokensBefore = outcome.tokensBefore, tokensAfter = outcome.tokensAfter,
                        utilizationBefore = utilization, coversUntilMs = it.coversUntil,
                    ),
                )
            }
            research.recall()?.let { record(session.addNote(it)) }
            return true
        } finally {
            _state.update { it.copy(isCompressing = false, contextUtilization = session.getContextUtilization()) }
        }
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
        homeProject = row.workspacePath
        workspace.checkpoints.beginTurn()
        workspace.memory.value = TaskMemory.decode(row.taskMemory)
        sawPrivateData = loaded.messages.any { message -> message.toolCalls.any { it.name == CONNECTOR } }
        session.restore(
            loaded.messages,
            loaded.summary?.let { compressor.summaryMessage(it) },
            loaded.coveredUntil,
        )
        store.setActive(row.sessionId, true)
        _state.update {
            it.copy(
                sessionName = row.displayName, linkedWorkspace = row.linkedWorkspace, thinkingText = "",
                streamingText = "", notice = null, contextUtilization = session.getContextUtilization(),
            )
        }
        homeMissing = !enterProject(row.workspacePath)
        if (homeMissing) {
            _state.update { it.copy(notice = context.getString(R.string.project_missing, row.linkedWorkspace)) }
        }
    }

    fun startNewSession() {
        replaceTurn { resetToNew() }
    }

    private fun resetToNew() {
        useSession(newId())
        homeProject = projectKey()
        homeMissing = false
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

    fun deleteSession(id: String) = leave(id) {
        store.delete(id)
        research.delete(id)
    }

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
            research.delete(sessionId)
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
        scope.launch {
            turnMutex.withLock {
                val key = projectKey()
                when {
                    key == homeProject -> linkCurrentProject()
                    key.isEmpty() && homeMissing -> Unit
                    homeProject.isEmpty() || messages.value.none { it.role == MessageRole.USER } -> adoptProject()
                    else -> resetToNew()
                }
            }
        }
    }

    suspend fun adoptProject() {
        homeProject = projectKey()
        homeMissing = false
        linkCurrentProject()
        store.setWorkspace(sessionId, _state.value.linkedWorkspace, homeProject)
    }

    private companion object {
        const val TAG = "AgentLoop"
        const val IDLE_MS = 20_000L
        const val WEB = "execute_web_research"
        const val CHECK = "quality_check"
        const val MEDIA = "create_media"
        const val PROMPT_TOKENS = 260
        const val LOG_SHARE = 0.6
        const val LOG_LEAST = 3_000
        const val LOG_USUAL = 8_000
        const val LOG_MOST = 12_000
        const val SPEECH_TOKENS = 1_600
        const val LABEL_TOKENS = 8
        const val SKILL = "use_skill"
        const val CONNECTOR = "use_connector"
        const val UNATTENDED_WAIT_MS = 15L * 60L * 1000L
        const val DECLINED = "The user declined this. Do not try it again; ask what they want instead."
        const val MAX_PROBLEM = 800
        const val MIN_NOTICE = 12
        const val MAX_REPEATS = 2
        const val MAX_STALE = 3
        const val STREAM_INTERVAL_MS = 50L
        const val PROJECT_SHARE = 0.12f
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
        val urlPattern = Regex("""https?://(?!localhost|127\.|10\.|192\.168\.)[^\s<>"'`*)\]]+""")
        val readPagePattern = Regex("""###[^\n(]*\((https?://[^)\s]+)\)""")
    }
}
