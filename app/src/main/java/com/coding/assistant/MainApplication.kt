package com.coding.assistant

import android.app.Application
import com.coding.assistant.agent.AgentAlerts
import com.coding.assistant.agent.AgentLoop
import com.coding.assistant.agent.AgentService
import com.coding.assistant.agent.SessionStore
import com.coding.assistant.agent.ToolRegistry
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.WorkspaceFiles
import com.coding.assistant.agent.tools.BusyBoxManager
import com.coding.assistant.agent.tools.CloneRepository
import com.coding.assistant.agent.tools.CreateMedia
import com.coding.assistant.agent.tools.EditWorkspaceFile
import com.coding.assistant.agent.tools.GitHubTool
import com.coding.assistant.agent.tools.GitTool
import com.coding.assistant.agent.tools.ReadFile
import com.coding.assistant.agent.tools.ReviewLog
import com.coding.assistant.agent.tools.RunShellCommand
import com.coding.assistant.agent.tools.SearchWorkspace
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.agent.tools.UpdatePlan
import com.coding.assistant.agent.tools.UseConnector
import com.coding.assistant.agent.tools.UseSkill
import com.coding.assistant.schedule.Scheduler
import com.coding.assistant.skills.SkillSets
import com.coding.assistant.skills.SkillStore
import com.coding.assistant.agent.tools.WebResearchTool
import com.coding.assistant.agent.tools.WriteFile
import com.coding.assistant.ai.ChatSession
import com.coding.assistant.ai.LlamaEngine
import com.coding.assistant.ai.LlamaEngineConfig
import com.coding.assistant.ai.MemoryFit
import com.coding.assistant.connectors.ConnectorCatalog
import com.coding.assistant.connectors.ConnectorManager
import com.coding.assistant.db.AppDatabase
import com.coding.assistant.downloader.CatalogModel
import com.coding.assistant.downloader.Chip
import com.coding.assistant.downloader.DeviceCompatChecker
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.downloader.ModelFactFinder
import com.coding.assistant.downloader.ModelFinder
import com.coding.assistant.downloader.ModelManager
import com.coding.assistant.downloader.ModelSpeed
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.net.Web
import com.coding.assistant.permissions.PermissionManager
import com.coding.assistant.ui.TaskGuard
import com.coding.assistant.logs.KnownReports
import com.coding.assistant.logs.LogReader
import com.coding.assistant.media.MediaStudio
import com.coding.assistant.voice.Transcriber
import com.coding.assistant.workspace.GitCredentialManager
import com.coding.assistant.workspace.GitService
import com.coding.assistant.workspace.WorkspaceManager
import com.coding.assistant.workspace.WorkspaceProject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainApplication : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var permissionManager: PermissionManager
        private set
    lateinit var gitCredentialManager: GitCredentialManager
        private set
    lateinit var connectors: ConnectorManager
        private set
    lateinit var shell: SimpleShell
        private set
    lateinit var workspaceManager: WorkspaceManager
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var modelSpeed: ModelSpeed
        private set
    lateinit var resourceMonitor: ResourceMonitor
        private set
    lateinit var engine: LlamaEngine
        private set
    lateinit var agent: AgentLoop
        private set

    lateinit var taskGuard: TaskGuard
        private set
    lateinit var alerts: AgentAlerts
        private set
    lateinit var scheduler: Scheduler
        private set
    lateinit var skills: SkillStore
        private set
    lateinit var exit: AppExit
        private set

    val device by lazy { DeviceCompatChecker(this).getCapabilities() }
    lateinit var startup: Job
        private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var transcriber: Transcriber
        private set
    lateinit var media: MediaStudio
        private set
    lateinit var skillSets: SkillSets
        private set
    val logs by lazy { LogReader { skillSets.packs } }
    val shared = MutableStateFlow<Shared?>(null)

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        if (File("/proc/self/cmdline").readText().substringBefore('\u0000').endsWith(MEDIA_PROCESS)) return
        Notifications.createChannels(this)
        settings = AppSettings(this)
        permissionManager = PermissionManager(this)
        resourceMonitor = ResourceMonitor(this)
        gitCredentialManager = GitCredentialManager(this)
        connectors = ConnectorManager(this, scope, gitCredentialManager::getGitHubToken)
        val web = Web()
        skillSets = SkillSets(File(filesDir, "skill-sets"), File(cacheDir, "skill-sets"), scope, web)
        skills = SkillStore(this, web, skillSets)
        modelSpeed = ModelSpeed(this)
        modelManager = ModelManager(
            this,
            ModelFinder(web, File(applicationInfo.nativeLibraryDir, "libllama.so")),
            ModelFactFinder(web),
            ::chip,
        )

        transcriber = Transcriber(this, settings, modelManager.modelsDir)
        media = MediaStudio(this, modelManager.modelsDir, { device.isSnapdragon && settings.value.allowNpu }) { device.totalRamMb }

        val git = GitService(gitCredentialManager::getGitHubToken)
        shell = SimpleShell(filesDir, cacheDir, packages = BusyBoxManager(this))
        refreshGitEnv()
        workspaceManager = WorkspaceManager(this, shell, git)
        shell.setWorkingDir(workspaceManager.getBaseDir())

        engine = LlamaEngine(this, LlamaEngineConfig(modelPath = modelManager.selectedModelPath())).also {
            it.projectorFor = modelManager::projectorFor
        }
        agent = buildAgent(git, web)
        taskGuard = TaskGuard(agent, scope)
        alerts = AgentAlerts(this).also(::registerActivityLifecycleCallbacks)
        exit = AppExit(this)
        scheduler = Scheduler(this)
        observe()
        agent.session.setGitHubContext(gitCredentialManager.hasGitHubToken())
        start()
    }

    private fun buildAgent(git: GitService, web: Web): AgentLoop {
        val workspace = ToolWorkspace()
        val token = gitCredentialManager::getGitHubToken
        val tools = ToolRegistry(
            listOf(
                ReadFile(workspace),
                SearchWorkspace(workspace),
                EditWorkspaceFile(workspace),
                WriteFile(workspace),
                RunShellCommand(shell, workspace),
                UpdatePlan(workspace),
                GitTool(git, workspace),
                GitHubTool(web, workspace, token),
                CloneRepository { url -> workspaceManager.cloneRepository(url).map { it.rootPath }.onSuccess { applyProject(); agent.adoptProject() } },
                WebResearchTool(web, workspace, token),
                UseConnector(connectors) { workspace.resultLimit },
                UseSkill({ skills.enabled }) { agent.chooser.load(it) },
                ReviewLog(workspace, logs, { agent.suggestSet(it) }, { agent.chooser.require(it) }) { agent.reportsFor(it) },
                CreateMedia(workspace) { media.kinds },
            ),
        )
        return AgentLoop(
            context = this,
            session = ChatSession(engine),
            engine = engine,
            workspace = workspace,
            tools = tools,
            store = SessionStore(AppDatabase.getInstance(this), listOf("attachments", "recordings").map { File(filesDir, it) }),
            settings = settings,
            shell = shell,
            git = git,
            projectContext = workspaceManager::describeProject,
            projectKey = workspaceManager::activeKey,
            projectName = workspaceManager::activeName,
            openProject = { key -> workspaceManager.openKey(key).also { applyProject() } },
            researchDir = File(filesDir, RESEARCH),
            skills = skills,
            skillSets = skillSets,
            isPrivate = connectors::isPrivate,
            media = media,
            logs = logs,
            reports = KnownReports(web, token, skillSets::archiveOf),
        )
    }

    private fun applyProject(project: WorkspaceProject? = workspaceManager.state.value.activeProject) {
        val base = workspaceManager.getBaseDir()
        val sandboxed = settings.value.sandbox
        val dir = project?.takeIf { it.rootUri == null }?.let { File(it.rootPath) }
        agent.workspace.project = dir
        agent.workspace.sandboxed = sandboxed
        agent.workspace.files = WorkspaceFiles(
            context = this,
            rootUri = project?.rootUri,
            root = project?.rootPath ?: base.path,
            sandbox = if (sandboxed) dir ?: base else null,
            readOnly = File(filesDir, RESEARCH),
        )
    }

    private fun observe() {
        scope.launch { alerts.watch(agent) }
        scope.launch { alerts.watchOffers(skillSets) { agent.state.value.sessionName } }
        scope.launch {
            combine(alerts.visible, agent.state.map { it.busy }, engine.state) { visible, busy, state ->
                !visible && !busy && state is LlamaEngine.EngineState.Ready && engine.activeBackend != "CPU"
            }.distinctUntilChanged().collect(exit::unloadWhenIdle)
        }
        scope.launch {
            combine(workspaceManager.state, settings.state.map { it.sandbox }, ::Pair)
                .distinctUntilChanged { (a, before), (b, after) -> a.activeProject?.key == b.activeProject?.key && a.baseDir == b.baseDir && before == after }
                .collect { (state, _) ->
                    applyProject(state.activeProject)
                    agent.onProjectChanged()
                }
        }
        scope.launch {
            settings.state.collect {
                engine.allowNpu = it.allowNpu
                engine.contextLimit = it.contextLimit
            }
        }
        scope.launch {
            agent.state.map { it.busy }.distinctUntilChanged().filter { it }.collect {
                runCatching { AgentService.start(this@MainApplication) }
            }
        }
        scope.launch {
            combine(ModelDownloadService.state.map { it.fileName }.distinctUntilChanged(), agent.state.map { it.busy to it.sessionId }.distinctUntilChanged(), ::Pair)
                .collect { agent.continueIfReady(getString(R.string.media_finish)) }
        }
        scope.launch {
            engine.perf.filter { it.tokens >= MIN_TIMED_TOKENS && it.decodeTps > 0f }.collect(::recordSpeed)
        }
        scope.launch {
            combine(agent.state.map { it.busy }.distinctUntilChanged(), agent.changedFiles, ::Pair).drop(1)
                .filter { (busy, _) -> !busy }.collect { workspaceManager.refresh() }
        }
    }

    private fun recordSpeed(perf: LlamaEngine.PerfStats) {
        val model = modelManager.modelFor(engine.currentModelPath) ?: return
        modelSpeed.record(model, perf.decodeTps.toDouble(), typical = engine.lastPlan?.fit != MemoryFit.PAGED)
    }

    suspend fun measureChip() {
        if (device.isSnapdragon && modelSpeed.profile.value.npu == null) engine.findNpu()?.let(modelSpeed::setNpu)
        if (modelSpeed.profile.value.memoryGbPerSecond <= 0) modelSpeed.setMemorySpeed(engine.measureMemorySpeed())
    }

    fun chip(): Chip = modelSpeed.profile.value.let { Chip(device.totalRamMb, npu = it.npu == true && settings.value.allowNpu, speeds = it) }

    private fun start() {
        scope.launch { modelManager.scanForModels(force = false) }
        scope.launch { scheduler.armAll() }
        scope.launch { skillSets.refresh() }
        startup = scope.launch {
            workspaceManager.restoreLastWorkspace()
            agent.resumeLatest()
        }
    }

    fun useModel(model: CatalogModel): Job {
        modelManager.selectModel(model)
        val path = modelManager.getModelFile(model.fileName).absolutePath
        return scope.launch {
            if (engine.isInitialized() && engine.currentModelPath == path) return@launch
            engine.switchModel(path)
            agent.refreshContext()
        }
    }

    fun loadModel() = useModel(modelManager.currentSelected())

    fun reloadModel() {
        if (!engine.isInitialized()) return
        scope.launch {
            engine.switchModel(engine.currentModelPath)
            agent.refreshContext()
        }
    }

    fun unloadModel() {
        agent.cancelGeneration()
        scope.launch { engine.release() }
    }

    suspend fun unloadIfIdle() {
        if (!alerts.visible.value && !agent.state.value.busy) engine.release()
    }

    fun deleteModel(model: CatalogModel): Job {
        val path = modelManager.getModelFile(model.fileName).absolutePath
        ModelDownloadService.cancelDownload(this, model.hfRepo)
        return scope.launch {
            if (engine.currentModelPath == path) {
                agent.cancelGeneration()
                engine.release()
            }
            modelManager.deleteModel(model)
        }
    }

    fun refreshGitEnv() {
        shell.setEnvOverrides(gitCredentialManager.getAuthEnv() + mapOf("GIT_TERMINAL_PROMPT" to "0"))
    }

    fun setGitHubToken(token: String) {
        gitCredentialManager.setGitHubToken(token)
        connectors.forget(ConnectorCatalog.GITHUB)
        agent.session.setGitHubContext(gitCredentialManager.hasGitHubToken())
        refreshGitEnv()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN && !agent.state.value.busy) scope.launch { engine.compactIdleMemory() }
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val runtime = Runtime.getRuntime()
                val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }
                val log = File(filesDir, "crash.log")
                if (log.length() > MAX_CRASH_LOG) log.delete()
                log.appendText("==== crash on thread '${thread.name}' (heap $usedMb/${runtime.maxMemory() / (1024 * 1024)} MB) ====\n$trace\n\n")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private companion object {
        private const val MIN_TIMED_TOKENS = 32L
        const val RESEARCH = "research"
        const val MEDIA_PROCESS = ":media"
        const val MAX_CRASH_LOG = 512 * 1024L
    }
}
