package com.coding.assistant.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File

class AudioRecorder(private val context: Context) {
    private val sampleRate = Wav.SPEECH_RATE
    @Volatile private var recording = false
    private var thread: Thread? = null
    private var outFile: File? = null

    val isRecording: Boolean get() = recording

    fun start(): Boolean {
        if (recording) return false
        val dir = File(context.filesDir, "recordings").apply { mkdirs() }
        val f = File(dir, "rec_${System.currentTimeMillis()}.wav")
        outFile = f
        recording = true
        thread = Thread { runCatching { recordLoop(f) }.onFailure { Log.e(TAG, "record", it) } }
            .also { it.start() }
        return true
    }

    fun stop(): String? {
        if (!recording) return null
        recording = false
        thread?.join(3000)
        thread = null
        val f = outFile ?: return null
        return if (f.exists() && f.length() > Wav.HEADER) f.absolutePath else null
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun recordLoop(f: File) {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRate)
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
        )
        val buf = ByteArray(minBuf)
        try {
            WavWriter(f, sampleRate).use { wav ->
                record.startRecording()
                while (recording) {
                    val n = record.read(buf, 0, buf.size)
                    if (n < 0) break
                    wav.write(buf, n)
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private companion object { const val TAG = "AudioRecorder" }
}
