package com.coding.assistant.ai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LlamaEngine(
    private val context: Context,
    private val config: LlamaEngineConfig,
) : PromptEngine {
    sealed class EngineState {
        data object Uninitialized : EngineState()
        data object Loading : EngineState()
        data object Ready : EngineState()
        data class Error(val message: String) : EngineState()
    }

    data class GenerationResult(val text: String, val error: String? = null)

    private val _state = MutableStateFlow<EngineState>(EngineState.Uninitialized)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val streamer = NpuStreamer()
    @Volatile private var handle: Long = 0L
    @Volatile private var activeModelPath: String = config.modelPath
    @Volatile var activeBackend: String = "CPU"
        private set
    @Volatile var multimodalReady: Boolean = false
        private set
    @Volatile override var hasChatTemplate: Boolean = false
        private set

    private val engineMutex = Mutex()

    data class PerfStats(val prefillTps: Float = 0f, val decodeTps: Float = 0f)
    private val _perf = MutableStateFlow(PerfStats())
    val perf: StateFlow<PerfStats> = _perf.asStateFlow()

    @Volatile private var ndev = 2

    private fun computeNdev(modelBytes: Long): Int {
        val mb = modelBytes / (1024L * 1024L)
        return (((mb + 1899) / 1900).toInt()).coerceIn(1, 4)
    }

    fun getStreamer(): NpuStreamer = streamer

    fun setTools(providers: Any?) {  }

    fun isInitialized(): Boolean = handle != 0L && _state.value is EngineState.Ready

    fun isModelPresent(): Boolean = try { File(activeModelPath).exists() } catch (_: Exception) { false }

    val currentModelPath: String get() = activeModelPath

    val contextTokens: Int get() = config.maxTokens

    val genTokens: Int get() = MAX_GEN_TOKENS.coerceAtMost(contextTokens / 3).coerceAtLeast(256)

    val promptBudgetTokens: Int get() = (contextTokens - genTokens - 64).coerceAtLeast(512)

    suspend fun switchModel(newModelPath: String): Result<Unit> {
        release()
        activeModelPath = newModelPath
        multimodalReady = false
        hasChatTemplate = false
        return initialize()
    }

    suspend fun initialize(): Result<Unit> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            try {
                val modelFile = File(activeModelPath)
                if (!modelFile.exists()) {
                    _state.value = EngineState.Error("Model not found: $activeModelPath")
                    return@withLock Result.failure(IllegalStateException("Model not found"))
                }
                _state.value = EngineState.Loading

                val hexDir = extractHexagonLibs()
                nativeInit(hexDir.absolutePath, MAX_HTP_SESSIONS)
                ndev = computeNdev(modelFile.length())
                Log.i(TAG, "using $ndev HTP session(s) for ${modelFile.name} (${modelFile.length() / (1024 * 1024)} MB)")

                val flashAttn = true
                val h = nativeLoadModel(
                    activeModelPath,
                    config.maxTokens,
                    99,
                    flashAttn,
                    config.temperature,
                    config.topP,
                    config.topK,
                    ndev,
                )
                if (h == 0L) {
                    _state.value = EngineState.Error("Failed to load model into llama.cpp")
                    return@withLock Result.failure(IllegalStateException("model load failed"))
                }
                handle = h
                activeBackend = runCatching { nativeBackend(h) }.getOrDefault("CPU")
                hasChatTemplate = runCatching {
                    nativeApplyChatTemplate(h, arrayOf("user"), arrayOf("hi"), true).isNotEmpty()
                }.getOrDefault(false)
                Log.i(TAG, "model chat template available: $hasChatTemplate")

                runCatching {
                    val mmproj = modelFile.parentFile?.listFiles()
                        ?.firstOrNull { it.name.startsWith("mmproj") && it.name.endsWith(".gguf") }
                    if (mmproj != null) {
                        multimodalReady = nativeInitMtmd(h, mmproj.absolutePath, false)
                        Log.i(TAG, "multimodal projector ${mmproj.name}: ready=$multimodalReady")
                    } else {
                        Log.i(TAG, "no mmproj projector found — image/audio disabled")
                    }
                }

                _state.value = EngineState.Ready
                Log.i(TAG, "Loaded ${modelFile.name} on $activeBackend (ndev=$ndev, mm=$multimodalReady, " +
                    "ctx=$contextTokens, gen=$genTokens, promptBudget=$promptBudgetTokens)")
                Result.success(Unit)
            } catch (e: Throwable) {
                _state.value = EngineState.Error(e.message ?: "init failed")
                Result.failure(e as? Exception ?: RuntimeException(e))
            }
        }
    }

    private inner class TokenSink {
        @Suppress("unused")
        fun onToken(piece: String) {
            if (piece.isNotEmpty()) streamer.onText(piece)
        }
    }

    suspend fun initMultimodal(mmprojPath: String): Boolean = withContext(Dispatchers.IO) {
        val h = handle
        if (h == 0L) return@withContext false
        if (!File(mmprojPath).exists()) {
            Log.w(TAG, "mmproj not found: $mmprojPath")
            return@withContext false
        }
        val ok = runCatching { nativeInitMtmd(h, mmprojPath, false) }.getOrDefault(false)
        multimodalReady = ok
        Log.i(TAG, "initMultimodal($mmprojPath) -> $ok")
        ok
    }

    override fun countTokens(text: String): Int {
        val h = handle
        if (h == 0L || text.isEmpty()) return text.length / 4
        return runCatching { nativeCountTokens(h, text) }.getOrNull()?.takeIf { it > 0 }
            ?: (text.length / 4)
    }

    override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? {
        val h = handle
        if (h == 0L || !hasChatTemplate || roles.isEmpty()) return null
        return runCatching {
            nativeApplyChatTemplate(h, roles.toTypedArray(), contents.toTypedArray(), true)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    suspend fun generate(
        prompt: String,
        mediaPaths: List<String> = emptyList(),
        keepHeadTokens: Int = 0,
    ): GenerationResult = withContext(Dispatchers.Default) {
        val h = handle
        if (h == 0L) {
            streamer.onStreamError("Engine not initialized")
            return@withContext GenerationResult("", "Engine not initialized")
        }
        engineMutex.withLock {
            streamer.isGenerating = true
            streamer.lastError = null
            try {
                if (mediaPaths.isNotEmpty() && !multimodalReady) {
                    val msg = "⚠️ I can't actually see the attached image/audio — this model's " +
                        "multimodal projector (mmproj) isn't loaded, so vision/audio is disabled. " +
                        "Re-download this model (its mmproj file must sit next to the .gguf) to " +
                        "enable image and audio analysis. I won't guess at what the file contains."
                    streamer.onText(msg)
                    streamer.onStreamComplete()
                    return@withLock GenerationResult(msg)
                }
                val maxGen = genTokens
                val result = if (mediaPaths.isNotEmpty()) {
                    val err = arrayOfNulls<String>(1)
                    val text = nativeGenerateMultimodal(
                        h, prompt, mediaPaths.toTypedArray(), maxGen, TokenSink(), err,
                    )
                    if (text.isEmpty() && err[0] != null) {
                        streamer.onStreamError(err[0]!!)
                        return@withLock GenerationResult("", err[0])
                    }
                    text
                } else {
                    nativeGenerate(h, prompt, maxGen, keepHeadTokens, TokenSink())
                }
                Log.i(TAG, "generate returned ${result.length} chars; head='${result.take(80)}'")
                runCatching {
                    _perf.value = PerfStats(nativePrefillTps(h), nativeDecodeTps(h))
                }
                streamer.onStreamComplete()
                GenerationResult(result)
            } catch (e: Throwable) {
                val msg = e.message ?: "generation failed"
                streamer.onStreamError(msg)
                GenerationResult("", msg)
            }
        }
    }

    fun requestCancel() {
        val h = handle
        if (h != 0L) runCatching { nativeCancel(h) }
    }

    suspend fun release() {
        requestCancel()
        engineMutex.withLock {
            val h = handle
            handle = 0L
            multimodalReady = false
            hasChatTemplate = false
            if (h != 0L) runCatching { nativeFree(h) }
            _state.value = EngineState.Uninitialized
        }
    }

    private fun extractHexagonLibs(): File {
        val dir = File(context.filesDir, "hexagon").apply { mkdirs() }
        val assets = context.assets
        val names = runCatching { assets.list("hexagon")?.toList() }.getOrNull() ?: emptyList()
        for (name in names) {
            val out = File(dir, name)
            runCatching {
                val assetSize = assets.openFd("hexagon/$name").use { it.length }
                if (!out.exists() || out.length() != assetSize) {
                    assets.open("hexagon/$name").use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                    Log.i(TAG, "extracted hexagon lib $name (${out.length()} bytes)")
                }
                out.setReadable(true, false)
            }.onFailure {
                runCatching {
                    if (!out.exists()) {
                        assets.open("hexagon/$name").use { input ->
                            out.outputStream().use { o -> input.copyTo(o) }
                        }
                    }
                    out.setReadable(true, false)
                }
            }
        }
        return dir
    }

    private external fun nativeInit(hexLibDir: String, ndev: Int)
    private external fun nativeLoadModel(
        path: String, nCtx: Int, nGpuLayers: Int, flashAttn: Boolean,
        temp: Float, topP: Float, topK: Int, nUseDevices: Int,
    ): Long
    private external fun nativeBackend(handle: Long): String
    private external fun nativeDecodeTps(handle: Long): Float
    private external fun nativePrefillTps(handle: Long): Float
    private external fun nativeCountTokens(handle: Long, text: String): Int
    private external fun nativeApplyChatTemplate(
        handle: Long, roles: Array<String>, contents: Array<String>, addAssistant: Boolean,
    ): String
    private external fun nativeGenerate(
        handle: Long, prompt: String, maxTokens: Int, nKeepHead: Int, cb: Any,
    ): String
    private external fun nativeInitMtmd(handle: Long, mmprojPath: String, useGpu: Boolean): Boolean
    private external fun nativeMultimodalReady(handle: Long): Boolean
    private external fun nativeGenerateMultimodal(
        handle: Long, prompt: String, mediaPaths: Array<String>, maxTokens: Int, cb: Any,
        err: Array<String?>,
    ): String
    private external fun nativeCancel(handle: Long)
    private external fun nativeFree(handle: Long)

    companion object {
        private const val TAG = "LlamaEngine"
        private const val MAX_GEN_TOKENS = 4096
        private const val MAX_HTP_SESSIONS = 4
        init { System.loadLibrary("llama_jni") }
    }
}
