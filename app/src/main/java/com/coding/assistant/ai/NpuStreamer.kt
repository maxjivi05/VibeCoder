package com.coding.assistant.ai

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class NpuStreamer {
    companion object {
        const val STREAM_END = "\u0000STREAM_END\u0000"
        const val STREAM_ERROR = "\u0000STREAM_ERROR\u0000"
    }

    private val _textFlow = MutableSharedFlow<String>(
        replay = 0,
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
