package com.coding.assistant.media

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.coding.assistant.voice.Wav
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

object MediaWriter {
    fun isBlank(colors: IntArray): Boolean = colors.all { it == colors[0] }

    fun argb(width: Int, height: Int, channels: Int, pixels: ByteArray): IntArray = IntArray(width * height) { i ->
        val at = i * channels
        fun value(offset: Int) = pixels[at + offset].toInt() and 0xFF
        if (channels == 1) Colors.pack(value(0), value(0), value(0)) else Colors.pack(value(0), value(1), value(2))
    }

    fun png(file: File, width: Int, height: Int, colors: IntArray) {
        val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
        file.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("The picture could not be saved") }
    }

    fun wav(file: File, rate: Int, channels: Int, samples: FloatArray) {
        val peak = samples.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
        val scale = Short.MAX_VALUE * (if (peak > 1f) 1f / peak else if (peak > SILENCE) minOf(LOUD / peak, MOST_GAIN).coerceAtLeast(1f) else 1f)
        file.outputStream().buffered().use { out ->
            out.write(Wav.header(samples.size.toLong() * Wav.SAMPLE_BYTES, rate, channels))
            samples.asSequence().chunked(BLOCK).forEach { part ->
                val buffer = ByteBuffer.allocate(part.size * Wav.SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                part.forEach { buffer.putShort((it * scale).toInt().toShort()) }
                out.write(buffer.array())
            }
        }
    }

    private const val BLOCK = 8_192
    private const val SILENCE = 0.01f
    private const val LOUD = 0.9f
    private const val MOST_GAIN = 6f
}

object Colors {
    fun pack(red: Int, green: Int, blue: Int): Int = 0xFF shl 24 or (red shl 16) or (green shl 8) or blue

    fun yuv(colors: IntArray, width: Int, height: Int, set: (plane: Int, x: Int, y: Int, value: Int) -> Unit) {
        for (y in 0 until height) for (x in 0 until width) {
            val color = colors[y * width + x]
            val red = color shr 16 and 0xFF
            val green = color shr 8 and 0xFF
            val blue = color and 0xFF
            set(0, x, y, (66 * red + 129 * green + 25 * blue + 128 shr 8) + 16)
            if (x % 2 == 0 && y % 2 == 0) {
                set(1, x / 2, y / 2, (-38 * red - 74 * green + 112 * blue + 128 shr 8) + 128)
                set(2, x / 2, y / 2, (112 * red - 94 * green - 18 * blue + 128 shr 8) + 128)
            }
        }
    }
}

class VideoWriter(file: File, private val width: Int, private val height: Int, private val fps: Int) : Closeable {
    private val codec = MediaCodec.createEncoderByType(TYPE)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var frames = 0

    init {
        val format = MediaFormat.createVideoFormat(TYPE, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, width * height * fps / 4)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun add(colors: IntArray) {
        val index = nextInput()
        val image = codec.getInputImage(index) ?: throw IOException("The video encoder gave no picture")
        val planes = image.planes
        Colors.yuv(colors, width, height) { plane, x, y, value ->
            planes[plane].let { it.buffer.put(y * it.rowStride + x * it.pixelStride, value.toByte()) }
        }
        codec.queueInputBuffer(index, 0, width * height * 3 / 2, frames++ * MICROS / fps, 0)
        drain(false)
    }

    private fun nextInput(): Int {
        repeat(ATTEMPTS) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) return index
            drain(false)
        }
        throw IOException("The video encoder stopped")
    }

    private fun drain(end: Boolean) {
        val info = MediaCodec.BufferInfo()
        var idle = 0
        while (idle < ATTEMPTS) {
            val index = codec.dequeueOutputBuffer(info, if (end) WAIT_US else 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (index >= 0) {
                val data = codec.getOutputBuffer(index)
                if (data != null && track >= 0 && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer.writeSampleData(track, data, info)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (!end) return else idle++
        }
    }

    fun finish() {
        codec.queueInputBuffer(nextInput(), 0, 0, frames * MICROS / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        if (track < 0) throw IOException("The video is empty")
        muxer.stop()
    }

    override fun close() {
        runCatching { codec.stop() }
        codec.release()
        runCatching { muxer.release() }
    }

    private companion object {
        const val TYPE = "video/avc"
        const val WAIT_US = 10_000L
        const val ATTEMPTS = 500
        const val MICROS = 1_000_000L
    }
}
