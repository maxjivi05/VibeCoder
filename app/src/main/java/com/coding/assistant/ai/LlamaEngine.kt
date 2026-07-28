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

/**
 * Inference engine backed by llama.cpp with the Hexagon (NPU) backend.
 *
 * Feeds the app's already-formatted prompt to the low-level API as a raw completion,
 * streaming tokens through [NpuStreamer] for the live UI. The *authoritative* result is
 * the string [generate] returns — the stream is lossy by design (it drops chunks under
 * back-pressure) and must never be what tool calls are parsed from. Loads the model onto
 * the Snapdragon Hexagon NPU when available (HTP0..3), falling back to CPU otherwise.
 */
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

    /** Outcome of one generation: the complete text, or a reason it produced nothing. */
    data class GenerationResult(val text: String, val error: String? = null)

    private val _state = MutableStateFlow<EngineState>(EngineState.Uninitialized)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val streamer = NpuStreamer()
    @Volatile private var handle: Long = 0L
    // The GGUF currently targeted for load — starts at the configured path but can be
    // swapped at runtime via [switchModel] when the user selects a different model.
    @Volatile private var activeModelPath: String = config.modelPath
    @Volatile var activeBackend: String = "CPU"
        private set
    // True once the multimodal projector (mmproj) is loaded so images/audio work.
    @Volatile var multimodalReady: Boolean = false
        private set
    // True when the loaded GGUF carries a chat template llama.cpp can render, so prompts
    // go out in the exact format the model was trained on instead of the app's fallback.
    @Volatile override var hasChatTemplate: Boolean = false
        private set

    // Serializes generate / release / switchModel. Tearing a session down while a decode
    // loop still holds its pointers is a use-after-free; native guards the same window,
    // this keeps the Kotlin state machine honest too.
    private val engineMutex = Mutex()

    /** Real measured speed of the last generation (prompt + decode tokens/sec). */
    data class PerfStats(val prefillTps: Float = 0f, val decodeTps: Float = 0f)
    private val _perf = MutableStateFlow(PerfStats())
    val perf: StateFlow<PerfStats> = _perf.asStateFlow()

    // Number of parallel Hexagon DSP sessions. Each HTP session holds ~2 GB of weights.
    // Use the MINIMUM number that fits the model: fewer sessions means less per-token
    // cross-session sync overhead (faster decode), while big models still get split
    // across enough sessions to fit. Computed per model in [initialize].
    @Volatile private var ndev = 2

    private fun computeNdev(modelBytes: Long): Int {
        val mb = modelBytes / (1024L * 1024L)
        // ~1.9 GB usable per session (leave headroom for KV/compute buffers).
        return (((mb + 1899) / 1900).toInt()).coerceIn(1, 4)
    }

    fun getStreamer(): NpuStreamer = streamer

    /** No-op: tool calling is driven by the text prompt, not native tool providers. */
    fun setTools(providers: Any?) { /* handled via prompt */ }

    fun isInitialized(): Boolean = handle != 0L && _state.value is EngineState.Ready

    fun isModelPresent(): Boolean = try { File(activeModelPath).exists() } catch (_: Exception) { false }

    /** Path of the model the engine currently targets (for the UI to show/compare). */
    val currentModelPath: String get() = activeModelPath

    /** The real working context window (tokens) the engine allocates — RAM-sized. */
    val contextTokens: Int get() = config.maxTokens

    /**
     * Tokens reserved for one generation. This is the SINGLE source of truth for the
     * split between prompt and output: native computes its prompt cap as
     * `n_ctx - maxTokens - 4` from the very same number, so the two can't disagree and
     * silently trim the caller's prompt out from under it.
     */
    val genTokens: Int get() = MAX_GEN_TOKENS.coerceAtMost(contextTokens / 3).coerceAtLeast(256)

    /** How many prompt tokens the caller may build. Slightly under the native cap. */
    val promptBudgetTokens: Int get() = (contextTokens - genTokens - 64).coerceAtLeast(512)

    /**
     * Swap to a different model at runtime: unload the current one and load [newModelPath].
     * State transitions Uninitialized → Loading → Ready/Error as with [initialize].
     */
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

                // Extract the Hexagon HTP skels from assets so the DSP loader can find them.
                val hexDir = extractHexagonLibs()
                // Register the max number of HTP sessions (once); each model then uses only the
                // minimum it needs (set below) for the fastest decode without re-registering.
                nativeInit(hexDir.absolutePath, MAX_HTP_SESSIONS)
                ndev = computeNdev(modelFile.length())
                Log.i(TAG, "using $ndev HTP session(s) for ${modelFile.name} (${modelFile.length() / (1024 * 1024)} MB)")

                val flashAttn = true
                val h = nativeLoadModel(
                    activeModelPath,
                    config.maxTokens,           // n_ctx
                    99,                          // offload all layers
                    flashAttn,
                    config.temperature,
                    config.topP,
                    config.topK,
                    ndev,                        // HTP sessions to use for this model
                )
                if (h == 0L) {
                    _state.value = EngineState.Error("Failed to load model into llama.cpp")
                    return@withLock Result.failure(IllegalStateException("model load failed"))
                }
                handle = h
                activeBackend = runCatching { nativeBackend(h) }.getOrDefault("CPU")
                // Probe the template once so buildPrompt knows which path to take.
                hasChatTemplate = runCatching {
                    nativeApplyChatTemplate(h, arrayOf("user"), arrayOf("hi"), true).isNotEmpty()
                }.getOrDefault(false)
                Log.i(TAG, "model chat template available: $hasChatTemplate")

                // Auto-load the multimodal projector (mmproj-*.gguf next to the model) so
                // the model can analyze images and audio. Encoder runs on CPU; LLM on NPU.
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

    /** Callback object invoked from JNI per generated piece (name must survive R8). */
    private inner class TokenSink {
        @Suppress("unused") // called from native
        fun onToken(piece: String) {
            if (piece.isNotEmpty()) streamer.onText(piece)
        }
    }

    /**
     * Load the multimodal projector so the model can see images and hear audio.
     * The vision/audio encoder runs on CPU (useGpu=false) — the Hexagon NPU can't
     * run the clip graph — while the LLM decode still runs on the NPU.
     */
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

    /**
     * Exact token count for [text] using the model's own vocab, or a chars/4 estimate
     * when no model is loaded. The estimate is ~25% low on source code, which is why the
     * real tokenizer is used wherever the context budget depends on it.
     */
    override fun countTokens(text: String): Int {
        val h = handle
        if (h == 0L || text.isEmpty()) return text.length / 4
        return runCatching { nativeCountTokens(h, text) }.getOrNull()?.takeIf { it > 0 }
            ?: (text.length / 4)
    }

    /**
     * Render a conversation with the GGUF's own chat template. Returns null when the
     * model ships no template llama.cpp can render, so the caller falls back to its
     * hand-rolled format. [roles] must be one of system/user/assistant per entry.
     */
    override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? {
        val h = handle
        if (h == 0L || !hasChatTemplate || roles.isEmpty()) return null
        return runCatching {
            nativeApplyChatTemplate(h, roles.toTypedArray(), contents.toTypedArray(), true)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Run one completion. Streams pieces to [NpuStreamer] for the live UI and returns the
     * COMPLETE text — callers must parse tool calls from the return value, never from the
     * stream. [keepHeadTokens] is the size of the system prompt: if the prompt still has
     * to be trimmed, those tokens at the front are preserved.
     */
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
                // Media attached but no multimodal projector loaded: DO NOT fall through to
                // the text-only path — the model would just hallucinate a description of an
                // image it never saw. Be honest about it instead of faking a result.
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

    /**
     * Unload the model. Suspends until any in-flight generation has finished, so the
     * native session is never freed out from under a running decode loop.
     */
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
                // Re-extract when missing OR when the bundled asset changed size — an app
                // update ships new skels, and a stale one silently breaks NPU init.
                val assetSize = assets.openFd("hexagon/$name").use { it.length }
                if (!out.exists() || out.length() != assetSize) {
                    assets.open("hexagon/$name").use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                    Log.i(TAG, "extracted hexagon lib $name (${out.length()} bytes)")
                }
                out.setReadable(true, false)
            }.onFailure {
                // openFd fails for compressed assets; fall back to a plain existence check.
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

    // ------------------------------------------------------------------
    // Native
    // ------------------------------------------------------------------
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
        // Ceiling on tokens per generation. Writing a full HTML/JS file inline needs
        // ~1500-2500 tokens, so a smaller cap truncates write_file mid-content and the
        // model retries forever. The effective value is min(this, n_ctx/3) — see
        // [genTokens] — so a small-RAM device trades output length for prompt room
        // instead of ending up with a negative prompt budget.
        private const val MAX_GEN_TOKENS = 4096
        // HTP sessions to register up-front (8-Elite class exposes HTP0..3). A model then
        // uses only as many as it needs.
        private const val MAX_HTP_SESSIONS = 4
        init { System.loadLibrary("llama_jni") }
    }
}
