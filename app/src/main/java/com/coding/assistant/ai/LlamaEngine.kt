package com.coding.assistant.ai

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.coding.assistant.R
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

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

    data class GenerationResult(val text: String, val error: String? = null, val reply: ModelReply? = null, val cutOff: Boolean = false)

    private val _state = MutableStateFlow<EngineState>(EngineState.Uninitialized)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    @Volatile private var handle: Long = 0L
    @Volatile private var activeModelPath: String = config.modelPath
    @Volatile var activeBackend: String = "CPU"
        private set
    @Volatile var multimodalReady: Boolean = false
        private set
    @Volatile override var supportsTools: Boolean = false
        private set
    @Volatile override var architecture: String = ""
        private set
    @Volatile var allowNpu: Boolean = config.allowNpu
    @Volatile private var npuFailed = false

    @Volatile var npuDeviceCount: Int = 0
        private set
    @Volatile private var loadedContext: Int = 0
    @Volatile var contextLimit: Int = 0
    @Volatile var lastPlan: MemoryPlan? = null
        private set

    private val producedTokens = AtomicLong(0)
    val tokensProduced: Long get() = producedTokens.get()

    @Volatile var projectorFor: (String) -> File? = { null }

    private val engineMutex = Mutex()
    private val guard = NpuGuard(context)
    @Volatile private var npuProven = false
    @Volatile var npuStatus: NpuStatus = NpuStatus.OFF
        private set
    @Volatile var npuError: String = ""
        private set

    fun retryNpu() {
        npuFailed = false
        guard.reset()
    }

    data class PerfStats(val prefillTps: Float = 0f, val decodeTps: Float = 0f, val tokens: Long = 0L)
    private val _perf = MutableStateFlow(PerfStats())
    val perf: StateFlow<PerfStats> = _perf.asStateFlow()

    private fun computeNdev(modelBytes: Long): Int {
        val mb = modelBytes / (1024L * 1024L)
        return (((mb + 1899) / 1900).toInt()).coerceIn(1, 4)
    }

    fun isInitialized(): Boolean = handle != 0L && _state.value is EngineState.Ready

    val currentModelPath: String get() = activeModelPath

    val contextTokens: Int get() = loadedContext.takeIf { it > 0 } ?: MemoryPlanner.MIN_CONTEXT

    val genTokens: Int
        get() = maxOf(minOf(MAX_GEN_TOKENS, contextTokens / 3), minOf(MAX_LONG_GEN_TOKENS, contextTokens / 4), 256)

    val promptBudgetTokens: Int get() = (contextTokens - genTokens - 64).coerceAtLeast(512)

    suspend fun switchModel(newModelPath: String): Result<Unit> {
        release(powerDown = false)
        npuFailed = false
        activeModelPath = newModelPath
        return initialize()
    }

    suspend fun initialize(): Result<Unit> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            if (handle != 0L) {
                _state.value = EngineState.Ready
                return@withLock Result.success(Unit)
            }
            if (!CpuFeatures.supported) {
                val reason = context.getString(R.string.cpu_unsupported)
                _state.value = EngineState.Error(reason)
                return@withLock Result.failure(IllegalStateException(reason))
            }
            val tryNpu = allowNpu && guard.allowed && !npuFailed
            try {
                val modelFile = File(activeModelPath)
                if (!modelFile.exists()) {
                    freeHandle()
                    _state.value = EngineState.Error("Model not found: $activeModelPath")
                    return@withLock Result.failure(IllegalStateException("Model not found"))
                }
                _state.value = EngineState.Loading

                if (tryNpu) guard.enter(NpuGuard.Stage.LOAD)
                val hexDir = extractHexagonLibs()
                nativeInit(hexDir.absolutePath, MAX_HTP_SESSIONS)
                npuDeviceCount = nativeNpuDeviceCount()
                val ndev = computeNdev(modelFile.length())

                val reclaimed = nativePageOut(IDLE_PAGE_OUT_BYTES)
                val plan = planMemory(modelFile, tryNpu && npuDeviceCount > 0)
                lastPlan = plan
                Log.i(TAG, "memory plan $plan after paging out ${reclaimed / MB} MB")
                if (plan.fit == MemoryFit.TOO_LARGE) error(TOO_LARGE)

                val h = nativeLoadModel(
                    activeModelPath.toByteArray(),
                    plan.contextTokens,
                    plan.allowNpu,
                    true,
                    plan.fit != MemoryFit.COMFORTABLE,
                    config.temperature,
                    config.topP,
                    config.topK,
                    ndev,
                    plan.npuLayers,
                )
                if (h == 0L) {
                    _state.value = EngineState.Error("Failed to load model into llama.cpp")
                    return@withLock Result.failure(IllegalStateException("model load failed"))
                }
                handle = h
                activeBackend = runCatching { nativeBackend(h) }.getOrDefault("CPU")
                npuStatus = when {
                    activeBackend == "NPU" -> NpuStatus.IN_USE
                    activeBackend != "CPU" -> NpuStatus.SHARED
                    !allowNpu -> NpuStatus.OFF
                    npuFailed -> NpuStatus.FAILED
                    !tryNpu -> NpuStatus.CRASHED
                    npuDeviceCount == 0 -> NpuStatus.NOT_FOUND
                    !plan.allowNpu -> NpuStatus.NO_ROOM
                    else -> NpuStatus.FAILED
                }
                npuError = String(nativeNpuError(), Charsets.UTF_8).trim()
                architecture = nativeArchitecture(h)
                supportsTools = nativeSupportsTools(h)
                loadedContext = nativeContextSize(h)

                _state.value = EngineState.Ready
                Log.i(TAG, "Loaded ${modelFile.name} on $activeBackend (" +
                    "ctx=$contextTokens, gen=$genTokens, promptBudget=$promptBudgetTokens)")
                Result.success(Unit)
            } catch (e: Throwable) {
                freeHandle()
                _state.value = EngineState.Error(e.message ?: "init failed")
                Result.failure(e as? Exception ?: RuntimeException(e))
            } finally {
                if (tryNpu) guard.leave(NpuGuard.Stage.LOAD)
                npuProven = false
            }
        }
    }

    private inner class TokenSink(
        private val onText: (String) -> Unit,
        private val onPartial: (ModelReply) -> Unit,
    ) {
        var reply: ModelReply? = null
            private set
        var cutOff = false
            private set

        @Suppress("unused")
        fun onLimit() {
            cutOff = true
        }

        @Suppress("unused")
        fun onReply(json: ByteArray, partial: Boolean) {
            val parsed = ModelReply.parse(String(json, Charsets.UTF_8)) ?: return
            if (partial) onPartial(parsed) else reply = parsed
        }

        @Suppress("unused")
        fun onToken(piece: ByteArray) {
            if (piece.isEmpty()) return
            producedTokens.incrementAndGet()
            onText(String(piece, Charsets.UTF_8))
        }
    }

    private fun planMemory(modelFile: File, npuAllowed: Boolean): MemoryPlan {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return MemoryPlanner.plan(
            modelBytes = modelFile.length(),
            metadata = GgufMetadata.read(modelFile),
            totalRam = mem.totalMem,
            availableRam = mem.availMem,
            npuAllowed = npuAllowed,
            contextLimit = contextLimit,
        )
    }

    suspend fun measureMemorySpeed(): Double = withContext(Dispatchers.IO) {
        if (_state.value is EngineState.Loading || !engineMutex.tryLock()) return@withContext 0.0
        try {
            nativeMemorySpeed(MEMORY_TEST_THREADS)
        } finally {
            engineMutex.unlock()
        }
    }

    suspend fun findNpu(): Boolean? = withContext(Dispatchers.IO) {
        if (!CpuFeatures.supported || !guard.allowed || !engineMutex.tryLock()) return@withContext null
        guard.enter(NpuGuard.Stage.LOAD)
        try {
            nativeInit(extractHexagonLibs().absolutePath, MAX_HTP_SESSIONS)
            nativeNpuDeviceCount().also { npuDeviceCount = it } > 0
        } catch (e: IOException) {
            Log.w(TAG, "could not look for the NPU", e)
            null
        } finally {
            guard.leave(NpuGuard.Stage.LOAD)
            engineMutex.unlock()
        }
    }

    suspend fun compactIdleMemory(): Long = withContext(Dispatchers.IO) {
        if (handle == 0L || !engineMutex.tryLock()) return@withContext 0L
        try {
            nativePageOut(IDLE_PAGE_OUT_BYTES).also { Log.i(TAG, "paged out ${it / MB} MB while idle") }
        } finally {
            engineMutex.unlock()
        }
    }

    private fun loadProjector(mmprojPath: String): Boolean {
        val h = handle
        if (h == 0L) return false
        if (multimodalReady) return true
        if (!File(mmprojPath).exists()) {
            Log.w(TAG, "mmproj not found: $mmprojPath")
            return false
        }
        val ok = runCatching { nativeInitMtmd(h, mmprojPath) }.getOrDefault(false)
        multimodalReady = ok
        Log.i(TAG, "initMultimodal($mmprojPath) -> $ok")
        return ok
    }

    override fun countTokens(text: String): Int {
        val h = handle
        if (h == 0L || text.isEmpty()) return text.length / 4
        return runCatching { nativeCountTokens(h, text.toByteArray()) }.getOrNull()?.takeIf { it > 0 }
            ?: (text.length / 4)
    }

    override fun prepareChat(messages: String, tools: String, think: Boolean): String? {
        val h = handle
        if (h == 0L) return null
        return runCatching { nativePrepareChat(h, messages.toByteArray(), tools.toByteArray(), think).toString(Charsets.UTF_8) }
            .getOrNull()?.takeIf { it.isNotEmpty() }
    }

    override fun applyChatTemplate(roles: List<String>, contents: List<String>): String? {
        val h = handle
        if (h == 0L || roles.isEmpty()) return null
        return runCatching {
            nativeApplyChatTemplate(
                h,
                roles.map { it.toByteArray() }.toTypedArray(),
                contents.map { it.toByteArray() }.toTypedArray(),
                true,
            ).toString(Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun cancelOnCompletion(h: Long): DisposableHandle? {
        val job = currentCoroutineContext()[Job] ?: return null
        return job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
            if (cause != null) nativeCancel(h)
        }
    }

    suspend fun generate(
        prompt: String,
        mediaPaths: List<String> = emptyList(),
        keepHeadTokens: Int = 0,
        maxTokens: Int = genTokens,
        onPartial: (ModelReply) -> Unit = {},
        onText: (String) -> Unit = {},
    ): GenerationResult {
        val before = producedTokens.get()
        val result = generateOnce(prompt, mediaPaths, keepHeadTokens, maxTokens, onPartial, onText)
        if (!npuFailed || activeBackend == "CPU") return result
        release()
        val reloaded = initialize()
        if (reloaded.isFailure || producedTokens.get() != before) return result
        return generateOnce(prompt, mediaPaths, keepHeadTokens, maxTokens.coerceAtMost(genTokens), onPartial, onText)
    }

    private suspend fun generateOnce(
        prompt: String,
        mediaPaths: List<String>,
        keepHeadTokens: Int,
        maxTokens: Int,
        onPartial: (ModelReply) -> Unit,
        onText: (String) -> Unit,
    ): GenerationResult = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            val h = handle
            if (h == 0L) return@withLock GenerationResult("", "the model is not loaded")
            if (mediaPaths.isNotEmpty() && !multimodalReady) {
                projectorFor(activeModelPath)?.let { loadProjector(it.absolutePath) }
            }
            if (mediaPaths.isNotEmpty() && !multimodalReady) {
                return@withLock GenerationResult("", MISSING_PROJECTOR)
            }
            currentCoroutineContext().ensureActive()
            val firstNpuRun = !npuProven && activeBackend != "CPU"
            if (firstNpuRun) guard.enter(NpuGuard.Stage.REPLY)
            nativeArm(h)
            val before = producedTokens.get()
            val cancelHook = cancelOnCompletion(h)
            try {
                val err = arrayOfNulls<String>(1)
                val sink = TokenSink(onText, onPartial)
                val bytes = if (mediaPaths.isNotEmpty()) {
                    nativeGenerateMultimodal(
                        h, prompt.toByteArray(), mediaPaths.toTypedArray(), maxTokens, sink, err,
                    )
                } else {
                    nativeGenerate(h, prompt.toByteArray(), maxTokens, keepHeadTokens, sink)
                }
                currentCoroutineContext().ensureActive()
                _perf.value = PerfStats(nativePrefillTps(h), nativeDecodeTps(h), producedTokens.get() - before)
                GenerationResult(String(bytes, Charsets.UTF_8), err[0], sink.reply, sink.cutOff)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                GenerationResult("", e.message ?: "generation failed")
            } finally {
                cancelHook?.dispose()
                if (firstNpuRun) guard.leave(NpuGuard.Stage.REPLY)
                if (nativeNpuFailed(h)) npuFailed = true
                npuProven = true
            }
        }
    }

    fun closing() = guard.abandon()

    suspend fun release(powerDown: Boolean = true) {
        val running = handle
        if (running != 0L) runCatching { nativeCancel(running) }
        engineMutex.withLock {
            freeHandle(powerDown)
            _state.value = EngineState.Uninitialized
        }
    }

    private fun freeHandle(powerDown: Boolean = true) {
        val h = handle
        handle = 0L
        multimodalReady = false
        architecture = ""
        supportsTools = false
        loadedContext = 0
        runCatching { nativeFree(h, powerDown) }
    }

    private fun extractHexagonLibs(): File {
        val dir = File(context.filesDir, "hexagon").apply { mkdirs() }
        val stamp = File(dir, "installed")
        val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (stamp.isFile && stamp.readText() == build) return dir
        dir.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
        HexagonArchive.unpack(context.assets.open("hexagon.zip.xz"), dir)
        stamp.writeText(build)
        return dir
    }

    private external fun nativeInit(hexLibDir: String, ndev: Int)
    private external fun nativeLoadModel(
        path: ByteArray, nCtx: Int, allowNpu: Boolean, flashAttn: Boolean, paged: Boolean,
        temp: Float, topP: Float, topK: Int, nUseDevices: Int, npuLayers: Int,
    ): Long
    private external fun nativePageOut(budgetBytes: Long): Long
    private external fun nativeMemorySpeed(threads: Int): Double
    private external fun nativeNpuError(): ByteArray
    private external fun nativeNpuDeviceCount(): Int
    private external fun nativeNpuFailed(handle: Long): Boolean
    private external fun nativeContextSize(handle: Long): Int
    private external fun nativeArchitecture(handle: Long): String
    private external fun nativeBackend(handle: Long): String
    private external fun nativeDecodeTps(handle: Long): Float
    private external fun nativePrefillTps(handle: Long): Float
    private external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    private external fun nativeSupportsTools(handle: Long): Boolean
    private external fun nativePrepareChat(handle: Long, messages: ByteArray, tools: ByteArray, think: Boolean): ByteArray
    private external fun nativeApplyChatTemplate(
        handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, addAssistant: Boolean,
    ): ByteArray
    private external fun nativeGenerate(
        handle: Long, prompt: ByteArray, maxTokens: Int, nKeepHead: Int, cb: Any,
    ): ByteArray
    private external fun nativeInitMtmd(handle: Long, mmprojPath: String): Boolean
    private external fun nativeGenerateMultimodal(
        handle: Long, prompt: ByteArray, mediaPaths: Array<String>, maxTokens: Int, cb: Any,
        err: Array<String?>,
    ): ByteArray
    private external fun nativeArm(handle: Long)
    private external fun nativeCancel(handle: Long)
    private external fun nativeFree(handle: Long, powerDown: Boolean)

    companion object {
        private const val TAG = "LlamaEngine"
        private const val MAX_GEN_TOKENS = 4096
        private const val MAX_LONG_GEN_TOKENS = 8192
        private const val MAX_HTP_SESSIONS = 4
        private const val MB = 1024L * 1024L
        private const val IDLE_PAGE_OUT_BYTES = 2048L * MB
        private const val TOO_LARGE =
            "not enough free memory for this model; close other apps or choose a smaller one"
        private const val MISSING_PROJECTOR =
            "this model's vision/audio projector is not loaded, so attachments cannot be analysed"
        private const val MEMORY_TEST_THREADS = 4

        init { System.loadLibrary("llama_jni") }
    }
}
