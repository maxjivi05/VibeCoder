package com.coding.assistant.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

class AudioRecorder(private val context: Context) {
    private val sampleRate = 16000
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
        return if (f.exists() && f.length() > 44L) f.absolutePath else null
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
        val raf = RandomAccessFile(f, "rw")
        writeWavHeader(raf, 0, sampleRate)
        var dataBytes = 0L
        val buf = ByteArray(minBuf)
        try {
            record.startRecording()
            while (recording) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) break
                if (n > 0) { raf.write(buf, 0, n); dataBytes += n }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            runCatching { writeWavHeader(raf, dataBytes, sampleRate) }
            raf.close()
        }
    }

    private fun writeWavHeader(raf: RandomAccessFile, dataBytes: Long, sampleRate: Int) {
        val channels = 1
        val bits = 16
        val byteRate = sampleRate * channels * bits / 8
        raf.seek(0)
        raf.writeBytes("RIFF")
        raf.write(intLE((36 + dataBytes).toInt()))
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        raf.write(intLE(16))
        raf.write(shortLE(1))
        raf.write(shortLE(channels))
        raf.write(intLE(sampleRate))
        raf.write(intLE(byteRate))
        raf.write(shortLE(channels * bits / 8))
        raf.write(shortLE(bits))
        raf.writeBytes("data")
        raf.write(intLE(dataBytes.toInt()))
    }

    private fun intLE(v: Int) = byteArrayOf(
        (v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(),
        ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte(),
    )
    private fun shortLE(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte())

    private companion object { const val TAG = "AudioRecorder" }
}
