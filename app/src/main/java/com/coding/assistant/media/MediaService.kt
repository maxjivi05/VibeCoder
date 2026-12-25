package com.coding.assistant.media

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.system.Os
import android.util.Log
import com.coding.assistant.R
import com.coding.assistant.ai.HexagonArchive
import java.io.File
import java.io.IOException

class MediaService : Service() {
    private val thread = HandlerThread("media", Process.THREAD_PRIORITY_DEFAULT).apply { start() }
    private val messenger by lazy { Messenger(Handler(thread.looper) { run(it.data, it.replyTo); true }) }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    private fun run(job: Bundle, client: Messenger) {
        fun reply(what: Int, first: Int = 0, second: Int = 0, text: String = "") = client.send(
            Message.obtain(null, what, first, second).apply { data = Bundle().apply { putString(TEXT, text) } },
        )
        try {
            val processor = Processor.valueOf(job.getString(PROCESSOR)!!)
            if (processor == Processor.NPU) Os.setenv("ADSP_LIBRARY_PATH", HexagonArchive.install(this, "hexagon-pictures").path, true)
            System.loadLibrary(job.getString(LIBRARY)!!)
            val extra = processor.options(MediaEngine.devices())
            if (extra == null) {
                reply(MISSING)
                return
            }
            val options = job.getStringArray(KEYS).orEmpty().zip(job.getStringArray(VALUES).orEmpty()).toMap() + extra
            val output = Output(File(job.getString(FILE)!!), job.getInt(WIDTH), job.getInt(HEIGHT), job.getInt(FPS), getString(R.string.media_blank), { reply(LOG, text = it) }) { step, steps -> reply(PROGRESS, step, steps) }
            val problem = output.use { MediaEngine.generate(options, it).ifEmpty { it.finish() } }
            if (problem.isEmpty()) reply(DONE) else reply(FAILED, text = problem)
        } catch (e: Throwable) {
            Log.e(TAG, "media job failed", e)
            reply(FAILED, text = e.message ?: e.javaClass.simpleName)
        }
    }

    private class Output(
        private val file: File, private val width: Int, private val height: Int, private val fps: Int, private val blank: String,
        private val note: (String) -> Unit, private val report: (Int, Int) -> Unit,
    ) : MediaEngine.Sink, AutoCloseable {
        private var video: VideoWriter? = null
        private var problem: String? = null
        private var written = false

        private fun guarded(block: () -> Unit) {
            if (problem != null) return
            try {
                block()
                written = true
            } catch (e: Exception) {
                problem = e.message ?: e.javaClass.simpleName
            }
        }

        override fun onProgress(step: Int, steps: Int) = report(step, steps)

        override fun onLog(line: ByteArray) {
            val text = String(line, Charsets.UTF_8).trimEnd()
            Log.i(TAG, text)
            if (text.isNotEmpty()) note(text)
        }

        override fun onFrame(index: Int, count: Int, width: Int, height: Int, channels: Int, pixels: ByteArray) = guarded {
            val colors = MediaWriter.argb(width, height, channels, pixels)
            if (fps > 0) (video ?: VideoWriter(file, width, height, fps).also { video = it }).add(colors)
            else if (index == 0) {
                if (MediaWriter.isBlank(colors)) throw IOException(blank)
                val same = this.width == width && this.height == height || this.width <= 0
                if (same) MediaWriter.png(file, width, height, colors)
                else {
                    val scaled = Bitmap.createScaledBitmap(Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888), this.width, this.height, true)
                    MediaWriter.png(file, this.width, this.height, IntArray(this.width * this.height).also { scaled.getPixels(it, 0, this.width, 0, 0, this.width, this.height) })
                }
            }
        }

        override fun onSound(rate: Int, channels: Int, samples: FloatArray) = guarded { MediaWriter.wav(file, rate, channels, samples) }

        fun finish(): String {
            guarded { video?.finish() }
            return problem ?: if (written && file.length() > 0) "" else throw IOException("Nothing was created")
        }

        override fun close() {
            video?.close()
        }
    }

    companion object {
        private const val TAG = "MediaService"
        const val LIBRARY = "library"
        const val PROCESSOR = "processor"
        const val KEYS = "keys"
        const val VALUES = "values"
        const val FILE = "file"
        const val WIDTH = "width"
        const val HEIGHT = "height"
        const val FPS = "fps"
        const val TEXT = "text"
        const val PROGRESS = 1
        const val DONE = 2
        const val FAILED = 3
        const val MISSING = 4
        const val LOG = 5
    }
}
