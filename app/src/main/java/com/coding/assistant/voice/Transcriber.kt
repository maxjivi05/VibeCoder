package com.coding.assistant.voice

import android.content.Context
import com.coding.assistant.AppSettings
import com.coding.assistant.R
import com.coding.assistant.ai.CpuFeatures
import com.coding.assistant.downloader.DownloadState
import com.coding.assistant.downloader.ModelDownloadService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.sqrt

enum class SpeechModel(val fileName: String, val bytes: Long, val label: Int) {
    FAST("ggml-base-q8_0.bin", 81_768_585, R.string.speech_fast),
    ACCURATE("ggml-small-q8_0.bin", 264_464_607, R.string.speech_accurate);

    companion object {
        fun named(name: String?): SpeechModel = entries.firstOrNull { it.name == name } ?: FAST
    }
}

class Transcriber(private val context: Context, private val settings: AppSettings, private val modelsDir: File) {
    private val turn = Mutex()

    val model: SpeechModel get() = settings.value.speechModel

    private fun fileOf(model: SpeechModel) = File(modelsDir, model.fileName)

    fun installed(model: SpeechModel): Boolean = fileOf(model).isFile

    fun requireSupport() {
        if (!CpuFeatures.supported) throw IOException(context.getString(R.string.speech_unsupported))
    }

    fun startDownload(model: SpeechModel) =
        ModelDownloadService.startDownload(context, REPO, mapOf(model.fileName to model.fileName))

    fun delete(model: SpeechModel) {
        fileOf(model).delete()
    }

    suspend fun download(model: SpeechModel, onProgress: (Float) -> Unit): Boolean {
        startDownload(model)
        var started = false
        combine(ModelDownloadService.state, ModelDownloadService.queued) { state, queued -> state to queued }.first { (state, queued) ->
            val ours = state.fileName == model.fileName && state.active
            if (ours || REPO in queued) started = true
            if (ours && state.phase == DownloadState.Phase.DOWNLOADING) onProgress(state.progress)
            installed(model) || state.error != null || (started && !ours && REPO !in queued)
        }
        return installed(model)
    }

    suspend fun transcribe(wav: File, onProgress: (Float) -> Unit): List<SpeechEngine.Line> = turn.withLock {
        withContext(Dispatchers.IO) {
            val total = Wav.samples(wav)
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
            val lines = mutableListOf<SpeechEngine.Line>()
            WavReader(wav).use { reader ->
                SpeechEngine().use(fileOf(model)) { session ->
                    val block = FloatArray(minOf(total, CHUNK.toLong()).toInt())
                    var at = 0L
                    while (at < total) {
                        val read = reader.read(at, block)
                        if (read == 0) break
                        val count = if (at + read < total) quietCut(block, read) else read
                        if (hasSound(block, count)) {
                            val start = at
                            session.transcribe(block, count, threads) { onProgress((start + count * it) / total) }
                                .mapTo(lines) { it.copy(startMs = it.startMs + start * 1000 / Wav.SPEECH_RATE) }
                        }
                        at += count
                        onProgress(at.toFloat() / total)
                    }
                }
            }
            lines
        }
    }

    companion object {
        const val REPO = "ggerganov/whisper.cpp"
        private const val CHUNK = 120 * Wav.SPEECH_RATE
        private const val WINDOW = Wav.SPEECH_RATE / 5
        private const val SEARCH = 10 * Wav.SPEECH_RATE
        private const val SILENCE = 0.002f

        private fun loudness(samples: FloatArray, from: Int): Float {
            var sum = 0f
            for (i in from until from + WINDOW) sum += samples[i] * samples[i]
            return sqrt(sum / WINDOW)
        }

        fun quietCut(samples: FloatArray, count: Int): Int {
            val first = maxOf(count - SEARCH, 0)
            val quietest = (first..count - WINDOW step WINDOW).minByOrNull { loudness(samples, it) } ?: return count
            return quietest + WINDOW / 2
        }

        fun hasSound(samples: FloatArray, count: Int): Boolean =
            count >= WINDOW && (0..count - WINDOW step WINDOW).any { loudness(samples, it) > SILENCE }

        fun parse(output: String): List<SpeechEngine.Line> = output.lineSequence().mapNotNull { line ->
            val text = line.substringAfter('\t', "").trim()
            if (text.isEmpty()) null else line.substringBefore('\t').toLongOrNull()?.let { SpeechEngine.Line(it, text) }
        }.toList()

        fun format(lines: List<SpeechEngine.Line>): String =
            lines.joinToString("\n") { "[${clock(it.startMs)}] ${it.text}" }

        fun clock(ms: Long): String {
            val seconds = ms / 1000
            return if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60)
            else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
}
