package com.coding.assistant

import android.app.Application
import com.coding.assistant.agent.tools.BusyBoxManager
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.downloader.ModelManager
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.permissions.PermissionManager
import com.coding.assistant.workspace.GitCredentialManager
import com.coding.assistant.workspace.WorkspaceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import java.io.File

class MainApplication : Application() {

    lateinit var permissionManager: PermissionManager
        private set
    lateinit var workspaceManager: WorkspaceManager
        private set
    lateinit var bypassController: BypassController
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var gitCredentialManager: GitCredentialManager
        private set

    /** App-wide shell + package backend shared by the agent tools and workspace/git ops. */
    lateinit var shell: SimpleShell
        private set

    /** NPU/CPU/GPU usage sampler shown in the chat status bar. */
    val resourceMonitor: ResourceMonitor = ResourceMonitor()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** User's own persistent system instructions (Settings → Custom Instructions). Saved
     *  across launches and folded into the hidden system prompt fed to every model. */
    private val settingsPrefs by lazy { getSharedPreferences("vibe_settings", MODE_PRIVATE) }
    var customInstructions: String
        get() = settingsPrefs.getString("custom_instructions", "").orEmpty()
        set(value) { settingsPrefs.edit().putString("custom_instructions", value).apply() }

    override fun onCreate() {
        super.onCreate()
        instance = this
        installCrashLogger()

        permissionManager = PermissionManager(this)
        gitCredentialManager = GitCredentialManager(this)
        shell = SimpleShell(this).also {
            it.busyBox = BusyBoxManager(this)
            it.setEnvOverrides(gitCredentialManager.getAuthEnv() + mapOf("GIT_TERMINAL_PROMPT" to "0"))
        }
        workspaceManager = WorkspaceManager(this, shell)
        // Default the shell's cwd to the base working directory so agent-initiated
        // clones/commands land in the organized projects folder.
        shell.setWorkingDir(workspaceManager.getBaseDir())
        bypassController = BypassController(this)
        modelManager = ModelManager(this)
        val activityManager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        resourceMonitor.start(appScope) {
            val mi = android.app.ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
            if (mi.totalMem <= 0) 0
            else (((mi.totalMem - mi.availMem).toDouble() / mi.totalMem) * 100).toInt()
        }
    }

    /**
     * Persist uncaught JVM exceptions (including OutOfMemoryError) to files/crash.log before
     * the process dies, so a crash "after multiple interactions" is diagnosable via
     * `run-as com.coding.assistant cat files/crash.log` even without root/tombstone access.
     * Chains to the default handler so the OS still records/kills as usual.
     */
    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, err ->
            runCatching {
                val rt = Runtime.getRuntime()
                val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
                val maxMb = rt.maxMemory() / (1024 * 1024)
                val sw = java.io.StringWriter()
                err.printStackTrace(java.io.PrintWriter(sw))
                File(filesDir, "crash.log").appendText(
                    "==== crash on thread '${thread.name}' " +
                        "(heap ${usedMb}/${maxMb} MB) ====\n$sw\n\n"
                )
            }
            prev?.uncaughtException(thread, err)
        }
    }

    /** Refresh git auth env on the shared shell (call after the token changes). */
    fun refreshGitEnv() {
        if (::shell.isInitialized) {
            shell.setEnvOverrides(gitCredentialManager.getAuthEnv() + mapOf("GIT_TERMINAL_PROMPT" to "0"))
        }
    }

    companion object {
        lateinit var instance: MainApplication
            private set
    }
}
