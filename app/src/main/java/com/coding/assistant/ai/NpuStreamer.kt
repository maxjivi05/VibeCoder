package com.coding.assistant.ai

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Live token feed for the typewriter UI.
 *
 * DELIBERATELY LOSSY: pieces arrive on the native decode thread, which cannot suspend, so
 * emission is `tryEmit` into a bounded buffer and chunks are dropped under back-pressure
 * (or before the first subscriber attaches). That is fine for painting text on screen and
 * fatal for anything else — a dropped chunk in the middle of a tool call turns a valid
 * call into unparseable text. The authoritative output is the String returned by
 * [LlamaEngine.generate]; parse tool calls from that, never from this flow.
 */
class NpuStreamer {
    companion object {
        const val STREAM_END = "\u0000STREAM_END\u0000"
        const val STREAM_ERROR = "\u0000STREAM_ERROR\u0000"
    }

    private val _textFlow = MutableSharedFlow<String>(
        replay = 0,
        // Deep enough that a briefly-busy UI collector doesn't drop visible text; the
        // decode loop still never blocks on it.
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val textFlow: SharedFlow<String> = _textFlow.asSharedFlow()

    private val _completionFlow = MutableSharedFlow<Unit>(
        replay = 1,
        extraBufferCapacity = 0,
    )
    val completionFlow: SharedFlow<Unit> = _completionFlow.asSharedFlow()

    private val _errorFlow = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 4,
    )
    val errorFlow: SharedFlow<String> = _errorFlow.asSharedFlow()

    @Volatile
    var isGenerating: Boolean = false

    @Volatile
    var lastError: String? = null

    /**
     * Monotonic count of real decoded token pieces streamed out. The NPU gauge reads the
     * per-second delta of this to reflect ACTUAL DSP output rate (honest activity signal)
     * rather than a hardcoded value. Only incremented for genuine model output — the
     * STREAM_END / STREAM_ERROR control markers are emitted separately, not via onText.
     */
    @Volatile
    var tokensProduced: Long = 0L
        private set

    fun onText(chunk: String) {
        tokensProduced++
        _textFlow.tryEmit(chunk)
    }

    fun onStreamComplete() {
        isGenerating = false
        _textFlow.tryEmit(STREAM_END)
        _completionFlow.tryEmit(Unit)
    }

    fun onStreamError(message: String) {
        isGenerating = false
        lastError = message
        _textFlow.tryEmit(STREAM_ERROR)
        _errorFlow.tryEmit(message)
    }
}
