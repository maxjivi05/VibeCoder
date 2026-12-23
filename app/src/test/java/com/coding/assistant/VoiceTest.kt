package com.coding.assistant

import com.coding.assistant.ui.StagedAttachment
import com.coding.assistant.voice.MediaReader
import com.coding.assistant.voice.Resampler
import com.coding.assistant.voice.Transcriber
import com.coding.assistant.voice.Wav
import com.coding.assistant.voice.WavReader
import com.coding.assistant.voice.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun convert(rate: Int, channels: Int): FloatArray {
        val file = folder.newFile()
        val data = ByteBuffer.allocate(rate * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(rate) { i -> repeat(channels) { data.putShort((sin(2 * PI * 200 * i / rate) * 16000).toInt().toShort()) } }
        data.flip()
        WavWriter(file, Wav.SPEECH_RATE).use { wav -> Resampler(rate, channels, wav).apply { write(data, false) }.flush() }
        val samples = FloatArray(Wav.samples(file).toInt())
        WavReader(file).use { assertEquals(samples.size, it.read(0, samples)) }
        return samples
    }

    @Test fun `sound of any rate becomes one second of the same tone`() {
        for ((rate, channels) in listOf(8000 to 1, 16000 to 1, 22050 to 1, 44100 to 2, 48000 to 6)) {
            val samples = convert(rate, channels)
            assertTrue("$rate gave ${samples.size}", abs(samples.size - Wav.SPEECH_RATE) <= 2)
            val crossings = (1 until samples.size).count { samples[it - 1] < 0 && samples[it] >= 0 }
            assertTrue("$rate gave $crossings", crossings in 198..201)
            assertTrue("$rate peak ${samples.max()}", samples.max() in 0.44f..0.5f)
        }
    }

    @Test fun `long sound is cut where it is quiet`() {
        val samples = FloatArray(30 * Wav.SPEECH_RATE) { 0.3f }
        samples.fill(0f, 25 * Wav.SPEECH_RATE, 26 * Wav.SPEECH_RATE)
        assertTrue(Transcriber.quietCut(samples, samples.size) in 25 * Wav.SPEECH_RATE..26 * Wav.SPEECH_RATE)
        assertTrue(Transcriber.hasSound(samples, samples.size))
        assertFalse(Transcriber.hasSound(FloatArray(Wav.SPEECH_RATE), Wav.SPEECH_RATE))
    }

    @Test fun `recognised lines keep their times`() {
        val lines = Transcriber.parse("0\t Hello there\n65000\t and goodbye\n70000\t \nbroken\n")
        assertEquals("[0:00] Hello there\n[1:05] and goodbye", Transcriber.format(lines))
        assertEquals("1:01:01", Transcriber.clock(3_661_000))
    }

    @Test fun `a video is described by its transcript and spread out frames`() {
        val frames = List(8) { MediaReader.Frame(it * 1000L, "f$it.jpg") }
        val video = StagedAttachment(
            "v", "clip.mp4", StagedAttachment.Kind.VIDEO, durationMs = 8000, frames = frames,
            transcript = StagedAttachment.Transcript("/p/clip.txt", "[0:00] Hi"),
        )
        assertEquals(listOf("f2.jpg", "f6.jpg"), video.shownFrames(2).map { it.path })
        assertEquals(frames, video.shownFrames(8))
        assertTrue(video.shownFrames(0).isEmpty())
        assertTrue("[0:00] Hi" in video.note(emptyList()) && "frames" !in video.note(emptyList()))
        assertTrue("0:02, 0:06." in video.note(video.shownFrames(2)))
        assertTrue("No speech" in video.copy(transcript = StagedAttachment.Transcript("", "")).note(frames))
    }
}
