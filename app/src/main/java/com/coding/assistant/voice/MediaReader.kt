package com.coding.assistant.voice

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaReader(private val context: Context) {
    data class Frame(val atMs: Long, val path: String)

    suspend fun extractAudio(uri: Uri, target: File, onProgress: (Float) -> Unit): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { mime(extractor.getTrackFormat(it)).startsWith("audio/") } ?: return false
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val codec = MediaCodec.createDecoderByType(mime(format))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                WavWriter(target, Wav.SPEECH_RATE).use { decode(extractor, codec, format, it, onProgress) }
            } finally {
                codec.release()
            }
            return true
        } finally {
            extractor.release()
        }
    }

    private suspend fun decode(
        extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat, wav: WavWriter, onProgress: (Float) -> Unit,
    ) {
        val duration = if (input.containsKey(MediaFormat.KEY_DURATION)) input.getLong(MediaFormat.KEY_DURATION) else 0L
        val info = MediaCodec.BufferInfo()
        var resampler: Resampler? = null
        var float = false
        var sent = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!sent) {
                val slot = codec.dequeueInputBuffer(WAIT_US)
                if (slot >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(slot)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sent = true
                    } else {
                        codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val slot = codec.dequeueOutputBuffer(info, WAIT_US)
            if (slot < 0) continue
            if (info.size > 0) {
                val output = codec.getOutputFormat(slot)
                val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                float = output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                val active = resampler?.takeIf { it.rate == rate && it.channels == channels }
                    ?: Resampler(rate, channels, wav).also { resampler = it }
                val data = codec.getOutputBuffer(slot)!!
                data.position(info.offset).limit(info.offset + info.size)
                active.write(data.order(ByteOrder.LITTLE_ENDIAN), float)
                if (duration > 0) onProgress((info.presentationTimeUs.toFloat() / duration).coerceIn(0f, 1f))
            }
            codec.releaseOutputBuffer(slot, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        resampler?.flush()
    }

    suspend fun frames(uri: Uri, count: Int, target: (Int) -> File): Pair<Long, List<Frame>> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
            val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val sides = listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).map(::number)
            val sideways = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            val (width, height) = if (sideways) sides.reversed() else sides
            if (width <= 0 || height <= 0) return duration to emptyList()
            val scale = minOf(1f, FRAME_SIDE / maxOf(width, height))
            val frames = (0 until count).mapNotNull { index ->
                currentCoroutineContext().ensureActive()
                val at = duration * (2 * index + 1) / (2 * count)
                val picture = retriever.getScaledFrameAtTime(
                    at * 1000, MediaMetadataRetriever.OPTION_CLOSEST,
                    (width * scale).toInt().coerceAtLeast(2), (height * scale).toInt().coerceAtLeast(2),
                ) ?: return@mapNotNull null
                val file = target(index)
                file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                picture.recycle()
                Frame(at, file.path)
            }
            return duration to frames
        } finally {
            retriever.release()
        }
    }

    private fun mime(format: MediaFormat): String = format.getString(MediaFormat.KEY_MIME).orEmpty()

    private companion object {
        const val WAIT_US = 5_000L
        const val FRAME_SIDE = 768f
    }
}

class Resampler(val rate: Int, val channels: Int, private val wav: WavWriter) {
    private val out = ByteBuffer.allocate(16 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    private var phase = 0
    private var sum = 0f
    private var summed = 0
    private var held = 0f

    fun write(data: ByteBuffer, float: Boolean) {
        val frame = channels * if (float) 4 else 2
        while (data.remaining() >= frame) {
            var mixed = 0f
            repeat(channels) { mixed += if (float) data.getFloat() else data.getShort() / 32768f }
            add(mixed / channels)
        }
    }

    private fun add(sample: Float) {
        sum += sample
        summed++
        phase += Wav.SPEECH_RATE
        val next = sum / summed
        val steps = phase / rate
        for (step in 1..steps) put(held + (next - held) * step / steps)
        if (steps > 0) {
            phase -= steps * rate
            held = next
            sum = 0f
            summed = 0
        }
    }

    private fun put(value: Float) {
        if (!out.hasRemaining()) flush()
        out.putShort((value.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
    }

    fun flush() {
        wav.write(out.array(), out.position())
        out.clear()
    }
}
