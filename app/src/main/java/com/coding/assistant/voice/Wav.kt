package com.coding.assistant.voice

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    const val SPEECH_RATE = 16_000
    const val HEADER = 44L
    const val SAMPLE_BYTES = 2

    fun samples(file: File): Long = ((file.length() - HEADER) / SAMPLE_BYTES).coerceAtLeast(0)

    fun durationMs(file: File): Long = samples(file) * 1000 / SPEECH_RATE

    fun header(dataBytes: Long, sampleRate: Int, channels: Int = 1): ByteArray = ByteBuffer.allocate(HEADER.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt((HEADER - 8 + dataBytes).toInt()).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(channels.toShort()).putInt(sampleRate).putInt(sampleRate * channels * SAMPLE_BYTES)
        .putShort((channels * SAMPLE_BYTES).toShort()).putShort((SAMPLE_BYTES * 8).toShort())
        .put("data".toByteArray()).putInt(dataBytes.toInt()).array()
}

class WavWriter(file: File, private val sampleRate: Int) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0); write(Wav.header(0, sampleRate)) }
    private var written = 0L

    fun write(bytes: ByteArray, count: Int) {
        out.write(bytes, 0, count)
        written += count
    }

    override fun close() = out.use {
        it.seek(0)
        it.write(Wav.header(written, sampleRate))
    }
}

class WavReader(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val bytes = ByteArray(BLOCK * Wav.SAMPLE_BYTES)

    fun read(from: Long, into: FloatArray): Int {
        input.seek(Wav.HEADER + from * Wav.SAMPLE_BYTES)
        var count = 0
        while (count < into.size) {
            val wanted = minOf(bytes.size, (into.size - count) * Wav.SAMPLE_BYTES)
            val n = input.read(bytes, 0, wanted)
            if (n < Wav.SAMPLE_BYTES) break
            val samples = ByteBuffer.wrap(bytes, 0, n).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            while (samples.hasRemaining()) into[count++] = samples.get() / 32768f
        }
        return count
    }

    override fun close() = input.close()

    private companion object {
        const val BLOCK = 32_768
    }
}
