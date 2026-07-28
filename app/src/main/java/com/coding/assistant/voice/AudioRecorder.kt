package com.coding.assistant.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/**
 * Minimal microphone recorder that writes a 16 kHz mono PCM **WAV** file.
 *
 * WAV is used (not MP3/AAC) because Android's MediaRecorder can't encode MP3, while the
 * model's audio front-end (llama.cpp mtmd → miniaudio) decodes WAV/MP3/FLAC. Raw PCM
 * captured via [AudioRecord] wrapped in a RIFF/WAVE header is the reliable common format.
 *
 * Not thread-safe; drive it from one place (start → stop).
 */
class AudioRecorder(private val context: Context) {

    private val sampleRate = 16000
    @Volatile private var recording = false
    private var thread: Thread? = null
    private var outFile: File? = null

    val isRecording: Boolean get() = recording

    /** Begin capture. Returns false if already recording or the mic can't be opened. */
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

    /** Stop capture and finalize the WAV. Returns the file path, or null if nothing recorded. */
    fun stop(): String? {
        if (!recording) return null
        recording = false
        thread?.join(3000)
        thread = null
        val f = outFile ?: return null
        return if (f.exists() && f.length() > 44L) f.absolutePath else null
    }

    private fun recordLoop(f: File) {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRate) // ~0.5s floor
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
        )
        val raf = RandomAccessFile(f, "rw")
        writeWavHeader(raf, 0, sampleRate) // placeholder sizes; patched on stop
        var dataBytes = 0L
        val buf = ByteArray(minBuf)
        try {
            record.startRecording()
            while (recording) {
                val n = record.read(buf, 0, buf.size)
                if (n > 0) { raf.write(buf, 0, n); dataBytes += n }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            // Patch RIFF/data sizes now that the length is known.
            runCatching { writeWavHeader(raf, dataBytes, sampleRate) }
            raf.close()
        }
    }

    /** Write (or rewrite) the 44-byte RIFF/WAVE header for 16-bit mono PCM. */
    private fun writeWavHeader(raf: RandomAccessFile, dataBytes: Long, sampleRate: Int) {
        val channels = 1
        val bits = 16
        val byteRate = sampleRate * channels * bits / 8
        raf.seek(0)
        raf.writeBytes("RIFF")
        raf.write(intLE((36 + dataBytes).toInt()))
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        raf.write(intLE(16))                       // subchunk1 size (PCM)
        raf.write(shortLE(1))                      // audio format = PCM
        raf.write(shortLE(channels))
        raf.write(intLE(sampleRate))
        raf.write(intLE(byteRate))
        raf.write(shortLE(channels * bits / 8))    // block align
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
