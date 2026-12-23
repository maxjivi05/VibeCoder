package com.coding.assistant.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class SpeechEngine {
    data class Line(val startMs: Long, val text: String)

    suspend fun <T> use(model: File, block: suspend (Session) -> T): T {
        val handle = nativeOpen(model.path)
        if (handle == 0L) throw IOException("${model.name} could not be opened")
        try {
            return block(Session(handle))
        } finally {
            nativeClose(handle)
        }
    }

    inner class Session(private val handle: Long) {
        suspend fun transcribe(samples: FloatArray, count: Int, threads: Int, onProgress: (Float) -> Unit): List<Line> = coroutineScope {
            val finished = AtomicBoolean()
            val watcher = launch(Dispatchers.Default) {
                try {
                    while (true) {
                        delay(PROGRESS_MS)
                        onProgress(nativeProgress(handle) / 100f)
                    }
                } finally {
                    if (!finished.get()) nativeStop(handle)
                }
            }
            val bytes = nativeTranscribe(handle, samples, count, threads)
            finished.set(true)
            ensureActive()
            watcher.cancelAndJoin()
            Transcriber.parse(bytes?.toString(Charsets.UTF_8) ?: throw IOException("Speech recognition stopped"))
        }
    }

    private external fun nativeOpen(path: String): Long
    private external fun nativeTranscribe(handle: Long, samples: FloatArray, count: Int, threads: Int): ByteArray?
    private external fun nativeProgress(handle: Long): Int
    private external fun nativeStop(handle: Long)
    private external fun nativeClose(handle: Long)

    companion object {
        private const val PROGRESS_MS = 250L

        init { System.loadLibrary("speech_jni") }
    }
}
