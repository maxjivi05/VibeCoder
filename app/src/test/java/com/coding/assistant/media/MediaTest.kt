package com.coding.assistant.media

import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import com.coding.assistant.downloader.RankGoal
import com.coding.assistant.voice.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaTest {
    @get:Rule val folder = TemporaryFolder()

    private fun top(kind: MediaKind, ram: Int, goal: RankGoal) = MediaRanking.sorted(kind, ram, goal).first().id
    private fun model(id: String) = MediaCatalog.models.first { it.id == id }

    @Test
    fun `each list picks what suits the phone`() {
        assertEquals("flux2-klein-4b", top(MediaKind.IMAGE, 16_000, RankGoal.BEST))
        assertEquals("z-image-turbo", top(MediaKind.IMAGE, 16_000, RankGoal.CAPABLE))
        assertEquals("sdxs-512", top(MediaKind.IMAGE, 16_000, RankGoal.FASTEST))
        assertEquals("dreamshaper-8-lcm", top(MediaKind.IMAGE, 7_400, RankGoal.CAPABLE))
        assertEquals("fastwan-2.2-5b", top(MediaKind.VIDEO, 16_000, RankGoal.BEST))
        assertEquals("fastwan-1.3b", top(MediaKind.VIDEO, 12_000, RankGoal.BEST))
        assertEquals("fastwan-2.2-5b", top(MediaKind.VIDEO, 24_000, RankGoal.CAPABLE))
        assertEquals("supertonic-3", top(MediaKind.SPEECH, 7_400, RankGoal.BEST))
        assertEquals("ace-step-1.5", top(MediaKind.MUSIC, 16_000, RankGoal.CAPABLE))
        MediaKind.entries.forEach { kind -> assertTrue(kind.name, MediaCatalog.models.count { kind in it.kinds } >= 2) }
    }

    @Test
    fun `a downloaded model that fits is used and the user's pick wins`() {
        val all = { _: MediaModel -> true }
        assertNull(MediaRanking.choose(MediaKind.IMAGE, 16_000, { false }, null))
        assertEquals("sdxs-512", MediaRanking.choose(MediaKind.IMAGE, 16_000, { it.id == "sdxs-512" }, "z-image-turbo")?.id)
        assertEquals("z-image-turbo", MediaRanking.choose(MediaKind.IMAGE, 16_000, all, "z-image-turbo")?.id)
        assertFalse(MediaRanking.choose(MediaKind.IMAGE, 7_400, all, "z-image-turbo")?.id == "z-image-turbo")
    }

    @Test
    fun `one slow run moves every heavy model of that kind down`() {
        val order = MediaRanking.sorted(MediaKind.IMAGE, 16_000, RankGoal.BEST, mapOf("flux2-klein-4b" to 1_800.0)).map { it.id }
        assertEquals("sdxs-512", order.first())
        assertEquals("z-image-turbo", order.last())
        assertEquals("supertonic-3", MediaRanking.sorted(MediaKind.SPEECH, 16_000, RankGoal.BEST, mapOf("flux2-klein-4b" to 1_800.0)).first().id)
    }

    @Test
    fun `catalogue files are named once and point at real folders`() {
        MediaCatalog.models.flatMap { it.files }.groupBy { it.name }.values.forEach { assertEquals(1, it.distinctBy { f -> f.repo + f.source }.size) }
        assertEquals(MediaCatalog.models.size, MediaCatalog.models.map { it.id }.distinct().size)
        MediaCatalog.models.forEach { model -> assertTrue(model.id, model.licenseUrl.startsWith("https://") && model.kinds.isNotEmpty()) }
    }

    @Test
    fun `requests become sizes and lengths the models accept`() {
        val wide = MediaPlan.of(model("flux2-klein-4b"), MediaRequest(MediaKind.IMAGE, "x", "x.png", 1920, 1080), mapOf("vae" to "/v"))
        assertEquals(1920 to 1080, wide.width to wide.height)
        assertEquals("704", wide.options["width"])
        assertEquals("384", wide.options["height"])
        assertEquals("/v", wide.options["vae"])
        val clip = MediaPlan.of(model("wan2.1-1.3b"), MediaRequest(MediaKind.VIDEO, "x", "x.mp4", seconds = 60), emptyMap())
        assertEquals("81", clip.options["frames"])
        assertEquals(576 to 352, clip.width to clip.height)
        val song = MediaPlan.of(model("ace-step-1.5"), MediaRequest(MediaKind.MUSIC, "x", "x.wav", seconds = 900), emptyMap())
        assertEquals("120", song.options["request.duration_sec"])
    }

    @Test
    fun `speech uses a language and voice the model has`() {
        fun plan(id: String, language: String, voice: String = "") =
            MediaPlan.of(model(id), MediaRequest(MediaKind.SPEECH, "x", "x.wav", language = language, voice = voice), emptyMap()).options
        assertEquals(listOf("na", "es", "en", "na"), listOf("", "es", "en-US", "zh").map { plan("supertonic-3", it)["language"] })
        assertEquals(listOf("Auto", "zh", "Auto"), listOf("", "zh", "pl").map { plan("qwen3-tts-1.7b", it)["language"] })
        assertEquals("F1", plan("supertonic-3", "en")["request.voice_id"])
        assertEquals("Ryan", plan("qwen3-tts-1.7b", "en", "Male")["request.voice_id"])
    }

    @Test
    fun `songs with words go to a model that can sing them`() {
        val all = { _: MediaModel -> true }
        val sung = MediaRequest(MediaKind.MUSIC, "pop", "x.wav", lyrics = "[verse]\nla")
        assertEquals("ace-step-1.5", MediaRanking.choose(MediaKind.MUSIC, 16_000, all, "stable-audio-3-music", sung = true)?.id)
        assertEquals("stable-audio-3-music", MediaRanking.choose(MediaKind.MUSIC, 7_400, all, null, sung = true)?.id)
        assertNull(MediaRanking.choose(MediaKind.MUSIC, 16_000, { it.id == "stable-audio-3-music" }, null, sung = true))
        assertEquals("[verse]\nla", MediaPlan.of(model("ace-step-1.5"), sung, emptyMap()).options["request.lyrics"])
        assertNull(MediaPlan.of(model("stable-audio-3-music"), sung, emptyMap()).options["request.lyrics"])
    }

    @Test
    fun `clips play at the speed their model was made for`() {
        fun clip(id: String) = MediaPlan.of(model(id), MediaRequest(MediaKind.VIDEO, "x", "x.mp4"), emptyMap())
        assertEquals("49" to 24, clip("fastwan-2.2-5b").let { it.options["frames"] to it.fps })
        assertEquals("33" to 16, clip("fastwan-1.3b").let { it.options["frames"] to it.fps })
        assertEquals(704 to 416, clip("fastwan-2.2-5b").let { it.width to it.height })
        assertEquals(576 to 352, clip("wan2.1-1.3b").let { it.width to it.height })
        assertEquals(448 to 256, clip("fastwan-1.3b").let { it.width to it.height })
    }

    @Test
    fun `quiet sounds are raised and silence is left alone`() {
        fun first(vararg samples: Float) = folder.newFile().let { file ->
            MediaWriter.wav(file, 44_100, 1, samples)
            ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).getShort(44).toInt()
        }
        assertEquals(29_490f, first(0.3f, 0f).toFloat(), 2f)
        assertEquals(0.1f * 6 * 32_767, first(0.1f, 0f).toFloat(), 2f)
        assertEquals(163, first(0.005f, 0f))
    }

    @Test
    fun `the graphics chip is used when present and skipped after a crash`() {
        val image = model("sdxs-512")
        assertEquals(listOf(Processor.GPU, Processor.CPU), Processor.order(image, emptySet(), true))
        assertEquals(listOf(Processor.CPU), Processor.order(image, setOf(Processor.key(image, Processor.GPU)), true))
        assertEquals(listOf(Processor.CPU), Processor.order(model("supertonic-3"), emptySet(), true))
        assertNull(Processor.GPU.options(listOf("CPU\tARM")))
        assertEquals("diffusion=GPUOpenCL,te=cpu,vae=GPUOpenCL", Processor.GPU.options(listOf("CPU", "GPUOpenCL\tAdreno"))?.get("backend"))
    }

    @Test
    fun `the npu goes first for models it can run unless it is off or failed`() {
        val image = model("flux2-klein-4b")
        val others = listOf(Processor.GPU, Processor.CPU)
        assertEquals(listOf(Processor.NPU) + others, Processor.order(image, emptySet(), true))
        assertEquals(others, Processor.order(image, emptySet(), false))
        assertEquals(others, Processor.order(image, setOf(Processor.key(image, Processor.NPU)), true))
        assertNull(Processor.NPU.options(listOf("CPU\tARM", "GPUOpenCL\tAdreno")))
        val options = Processor.NPU.options(listOf("GPUOpenCL\tAdreno", "HTP0\tHexagon", "CPU\tARM"))
        assertEquals("diffusion=HTP0,te=cpu,vae=HTP0", options?.get("backend"))
        assertEquals("1", options?.get("vae_direct"))
    }

    @Test
    fun `the npu makes larger pictures where there is memory for them`() {
        val image = model("z-image-turbo")
        fun width(processor: Processor, ram: Int) =
            MediaPlan.of(image, MediaRequest(MediaKind.IMAGE, "x", "x.png"), emptyMap(), processor.side(image, ram)).options["width"]
        assertEquals("1024", width(Processor.NPU, 15_500))
        assertEquals("512", width(Processor.NPU, 11_500))
        assertEquals("512", width(Processor.GPU, 15_500))
    }

    @Test
    fun `a picture of one colour counts as blank`() {
        assertTrue(MediaWriter.isBlank(IntArray(9) { Colors.pack(0, 0, 0) }))
        assertFalse(MediaWriter.isBlank(IntArray(9) { Colors.pack(0, 0, it) }))
    }

    @Test
    fun `stereo sound is written with a correct header and loud samples are not clipped`() {
        val file = folder.newFile("a.wav")
        MediaWriter.wav(file, 44_100, 2, floatArrayOf(2f, -2f, 1f, 0f))
        val data = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(Wav.HEADER + 8, file.length())
        assertEquals(2, data.getShort(22).toInt())
        assertEquals(44_100 * 4, data.getInt(28))
        assertEquals(4, data.getShort(32).toInt())
        assertEquals(32_767, data.getShort(44).toInt())
        assertEquals(16_383, data.getShort(48).toInt())
    }

    @Test
    fun `colours keep their brightness in video`() {
        val seen = HashMap<Triple<Int, Int, Int>, Int>()
        Colors.yuv(IntArray(4) { Colors.pack(255, 255, 255) }, 2, 2) { plane, x, y, value -> seen[Triple(plane, x, y)] = value }
        assertEquals(6, seen.size)
        assertEquals(235, seen[Triple(0, 1, 1)])
        assertEquals(128, seen[Triple(1, 0, 0)])
        assertEquals(Colors.pack(1, 2, 3), MediaWriter.argb(1, 1, 3, byteArrayOf(1, 2, 3)).single())
    }
}
