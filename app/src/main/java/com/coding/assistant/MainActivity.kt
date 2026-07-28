package com.coding.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.coding.assistant.agent.AgentLoop
import com.coding.assistant.agent.ContextCompressor
import com.coding.assistant.agent.ToolRegistry
import com.coding.assistant.ai.*
import com.coding.assistant.db.AppDatabase
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.ui.navigation.AppNavigation
import com.coding.assistant.ui.theme.CodingAssistantTheme
import com.coding.assistant.ui.theme.NeuralBackground

class MainActivity : ComponentActivity() {

    private lateinit var agentLoop: AgentLoop

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MainApplication
        val db = AppDatabase.getInstance(this)

        // Size the model's token window to the device's RAM. This is the engine's real
        // capacity (prompt + generation) — the KV cache is allocated for it, and the
        // prompt must never exceed it or the native engine aborts.
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ramGb = memInfo.totalMem / (1024L * 1024L * 1024L)
        val contextTokens = when {
            ramGb >= 11 -> 12288
            ramGb >= 7 -> 8192
            else -> 4096
        }

        // llama.cpp engine — runs the Gemma 4 E4B q4_0 GGUF on the Hexagon NPU (HTP),
        // falling back to CPU if the DSP isn't reachable.
        val engine = LlamaEngine(
            context = app,
            config = LlamaEngineConfig(
                // The user-selected model (persisted); defaults to the Gemma 4 E4B NPU GGUF.
                modelPath = app.modelManager.selectedModelPath(),
                maxTokens = contextTokens,
            ),
        )

        // Token counts come from the model's own vocab via JNI once it is loaded
        // (chars/4 before that) — see LlamaEngine.countTokens.
        val session = GemmaSession(engine, contextWindow = contextTokens)
        val toolRegistry = ToolRegistry()
        val contextCompressor = ContextCompressor()

        agentLoop = AgentLoop(
            session = session,
            engine = engine,
            toolRegistry = toolRegistry,
            contextCompressor = contextCompressor,
            db = db,
            shell = app.shell,
        )

        // Initialize shell and git env early so tools work even without an open workspace
        agentLoop.updateWorkspaceFileAccess(app, null, null)
        // Feed the model the real, live tool descriptions (incl. BusyBox/pkg backend)
        session.updateToolDescriptions(toolRegistry.getToolDescriptions())
        session.setGitHubContext(app.gitCredentialManager.hasGitHubToken())

        setContent {
            CodingAssistantTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = NeuralBackground,
                ) {
                    AppNavigation(
                        app = app,
                        agentLoop = agentLoop,
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::agentLoop.isInitialized) {
            agentLoop.reset()
        }
    }
}
