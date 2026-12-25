package com.coding.assistant.media

import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaKind.EFFECT
import com.coding.assistant.agent.MediaKind.IMAGE
import com.coding.assistant.agent.MediaKind.MUSIC
import com.coding.assistant.agent.MediaKind.SPEECH
import com.coding.assistant.agent.MediaKind.VIDEO
import com.coding.assistant.agent.MediaRequest.Companion.FEMALE
import com.coding.assistant.agent.MediaRequest.Companion.MALE

data class MediaFile(val option: String, val repo: String, val source: String, val bytes: Long, val name: String = source.substringAfterLast('/'))

data class MediaModel(
    val id: String,
    val name: String,
    val description: String,
    val kinds: List<MediaKind>,
    val files: List<MediaFile>,
    val minRamMb: Int,
    val license: String,
    val licenseUrl: String,
    val quality: Double,
    val effort: Double,
    val options: Map<String, String>,
    val side: Int = 0,
    val gpu: Boolean = false,
    val npuSide: Int = 0,
    val fps: Int = 16,
    val languages: Set<String> = emptySet(),
    val anyLanguage: String = "",
    val voices: Map<String, String> = emptyMap(),
    val sings: Boolean = false,
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }
    val library: String get() = if (kinds.any { it == IMAGE || it == VIDEO }) "media_pictures" else "media_audio"
}

object MediaCatalog {
    private const val AUDIO = "audio-cpp/audio.cpp-gguf"
    private const val APACHE = "Apache 2.0"
    private const val STABILITY = "Stability Community"
    private const val STABILITY_URL = "https://stability.ai/license"

    private const val WAN_AVOID =
        "色调艳丽，过曝，静态，细节模糊不清，字幕，风格，作品，画作，画面，静止，整体发灰，最差质量，低质量，JPEG压缩残留，丑陋的" +
            "，残缺的，多余的手指，画得不好的手部，画得不好的脸部，畸形的，毁容的，形态畸形的肢体，手指融合，静止不动的画面，杂乱的背景，三条腿，背景人很多，倒着走"

    private val qwenEncoder = MediaFile("llm", "unsloth/Qwen3-4B-GGUF", "Qwen3-4B-Q4_0.gguf", 2_375_773_472L)
    private val wanEncoder = MediaFile("t5xxl", "city96/umt5-xxl-encoder-gguf", "umt5-xxl-encoder-Q4_K_S.gguf", 3_497_596_768L)
    private val wanDecoder = MediaFile("tae", "Kijai/WanVideo_comfy", "taew2_1.safetensors", 22_642_926L)

    val models: List<MediaModel> = listOf(
        MediaModel(
            id = "sdxs-512", name = "SDXS 512", description = "Simple pictures and textures in one step.", kinds = listOf(IMAGE),
            files = listOf(MediaFile("model", "akleine/sdxs-512", "sdxs.safetensors", 882_587_118L)),
            minRamMb = 3_584, license = "OpenRAIL++", licenseUrl = "https://huggingface.co/akleine/sdxs-512",
            quality = 1.0, effort = 1.0, options = mapOf("steps" to "1", "cfg" to "1"), side = 512, gpu = true,
        ),
        MediaModel(
            id = "dreamshaper-8-lcm", name = "DreamShaper 8 LCM", description = "Good art and characters on most phones.", kinds = listOf(IMAGE),
            files = listOf(MediaFile("model", "Lykon/dreamshaper-8-lcm", "DreamShaper8_LCM.safetensors", 2_133_804_992L)),
            minRamMb = 5_120, license = "OpenRAIL-M", licenseUrl = "https://huggingface.co/Lykon/dreamshaper-8-lcm",
            quality = 4.0, effort = 6.0, options = mapOf("steps" to "6", "cfg" to "1.5", "sampler" to "lcm", "scheduler" to "sgm_uniform"),
            side = 512, gpu = true,
        ),
        MediaModel(
            id = "flux2-klein-4b", name = "FLUX.2 klein 4B", description = "Follows the prompt closely and can write short text.",
            kinds = listOf(IMAGE),
            files = listOf(
                MediaFile("diffusion", "leejet/FLUX.2-klein-4B-GGUF", "flux-2-klein-4b-Q4_0.gguf", 2_460_378_560L),
                qwenEncoder,
                MediaFile("vae", "unsloth/FLUX.2-VAE", "split_files/vae/flux2-vae.safetensors", 336_213_556L),
            ),
            minRamMb = 10_240, license = APACHE, licenseUrl = "https://huggingface.co/black-forest-labs/FLUX.2-klein-4B",
            quality = 7.0, effort = 12.0,
            options = mapOf("steps" to "4", "cfg" to "1", "sampler" to "euler", "flash" to "1", "params_backend" to "te=disk"),
            side = 512, gpu = true, npuSide = 1_024,
        ),
        MediaModel(
            id = "z-image-turbo", name = "Z-Image Turbo", description = "The most detailed and realistic pictures.", kinds = listOf(IMAGE),
            files = listOf(
                MediaFile("diffusion", "leejet/Z-Image-Turbo-GGUF", "z_image_turbo-Q4_0.gguf", 3_683_370_944L),
                qwenEncoder,
                MediaFile("vae", "Comfy-Org/z_image_turbo", "split_files/vae/ae.safetensors", 335_304_388L),
            ),
            minRamMb = 11_264, license = APACHE, licenseUrl = "https://huggingface.co/Tongyi-MAI/Z-Image-Turbo",
            quality = 8.0, effort = 28.0,
            options = mapOf("steps" to "8", "cfg" to "1", "sampler" to "euler", "flash" to "1", "params_backend" to "te=disk"),
            side = 512, gpu = true, npuSide = 1_024,
        ),
        MediaModel(
            id = "fastwan-1.3b", name = "FastWan 2.1 1.3B", description = "Short, small clips in a few steps.", kinds = listOf(VIDEO),
            files = listOf(
                MediaFile("diffusion", "Kijai/WanVideo_comfy", "Wan2_1-T2V_FastWan_1_3B_bf16.safetensors", 2_979_733_736L), wanEncoder, wanDecoder,
            ),
            minRamMb = 10_240, license = APACHE, licenseUrl = "https://huggingface.co/FastVideo/FastWan2.1-T2V-1.3B-Diffusers",
            quality = 5.0, effort = 8.0,
            options = mapOf("steps" to "3", "cfg" to "1", "sampler" to "lcm", "sigmas" to "1,0.757,0.522,0", "flash" to "1", "params_backend" to "te=disk"),
            side = 448, gpu = true,
        ),
        MediaModel(
            id = "wan2.1-1.3b", name = "Wan 2.1 1.3B", description = "Steadier motion than FastWan. Much slower.", kinds = listOf(VIDEO),
            files = listOf(
                MediaFile("diffusion", "samuelchristlie/Wan2.1-T2V-1.3B-GGUF", "Wan2.1-T2V-1.3B-Q4_0.gguf", 865_581_280L), wanEncoder, wanDecoder,
            ),
            minRamMb = 7_168, license = APACHE, licenseUrl = "https://huggingface.co/Wan-AI/Wan2.1-T2V-1.3B",
            quality = 6.0, effort = 60.0,
            options = mapOf("steps" to "20", "cfg" to "6", "sampler" to "euler", "shift" to "3", "negative" to WAN_AVOID, "flash" to "1", "params_backend" to "te=disk"),
            side = 320, gpu = true,
        ),
        MediaModel(
            id = "wan2.2-5b", name = "Wan 2.2 5B", description = "The best clips a phone can hold. Can take an hour.", kinds = listOf(VIDEO),
            files = listOf(
                MediaFile("diffusion", "QuantStack/Wan2.2-TI2V-5B-GGUF", "Wan2.2-TI2V-5B-Q4_0.gguf", 3_029_086_560L), wanEncoder,
                MediaFile("vae", "QuantStack/Wan2.2-TI2V-5B-GGUF", "VAE/Wan2.2_VAE.safetensors", 1_409_400_960L),
            ),
            minRamMb = 14_336, license = APACHE, licenseUrl = "https://huggingface.co/Wan-AI/Wan2.2-TI2V-5B",
            quality = 8.0, effort = 160.0,
            options = mapOf(
                "steps" to "20", "cfg" to "5", "sampler" to "euler", "shift" to "5", "negative" to WAN_AVOID, "flash" to "1", "tiling" to "1",
                "params_backend" to "te=disk",
            ),
            side = 480, gpu = true, fps = 24,
        ),
        MediaModel(
            id = "supertonic-3", name = "Supertonic 3", description = "Quick, clear voices in 31 languages.", kinds = listOf(SPEECH),
            files = listOf(MediaFile("model", AUDIO, "Supertonic-3-GGUF/supertonic-3-q8_0.gguf", 193_181_124L)),
            minRamMb = 2_560, license = "OpenRAIL-M", licenseUrl = "https://huggingface.co/Supertone/supertonic-3",
            quality = 6.0, effort = 1.0, options = mapOf("family" to "supertonic", "task" to "tts"),
            languages = setOf(
                "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu",
                "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
            ),
            anyLanguage = "na", voices = mapOf(FEMALE to "F1", MALE to "M1"),
        ),
        MediaModel(
            id = "qwen3-tts-1.7b", name = "Qwen3 TTS 1.7B", description = "The most natural voice, in 10 languages.", kinds = listOf(SPEECH),
            files = listOf(
                MediaFile("model", AUDIO, "Qwen3-TTS-12Hz-1.7B-CustomVoice-GGUF/qwen3-tts-12hz-1.7b-customvoice-q8_0.gguf", 2_817_055_200L),
            ),
            minRamMb = 7_168, license = APACHE, licenseUrl = "https://huggingface.co/Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice",
            quality = 8.0, effort = 24.0, options = mapOf("family" to "qwen3_tts", "task" to "tts"),
            languages = setOf("zh", "en", "ja", "ko", "de", "fr", "ru", "pt", "es", "it"), anyLanguage = "Auto",
            voices = mapOf(FEMALE to "Vivian", MALE to "Ryan"),
        ),
        MediaModel(
            id = "stable-audio-3-music", name = "Stable Audio 3 Small Music", description = "Background music and loops.", kinds = listOf(MUSIC),
            files = listOf(MediaFile("model", AUDIO, "Stable-Audio-3-Small-Music-GGUF/stable-audio-3-small-music-q8_0.gguf", 1_683_576_608L)),
            minRamMb = 5_120, license = STABILITY, licenseUrl = STABILITY_URL,
            quality = 6.0, effort = 4.0, options = mapOf("family" to "stable_audio", "task" to "gen"),
        ),
        MediaModel(
            id = "ace-step-1.5", name = "ACE-Step 1.5 Turbo", description = "Whole songs, also with singing.", kinds = listOf(MUSIC),
            files = listOf(MediaFile("model", AUDIO, "ACE-Step1.5-GGUF/turbo/ace-step-1.5-turbo-q8_0.gguf", 6_185_468_096L)),
            minRamMb = 11_264, license = "MIT", licenseUrl = "https://huggingface.co/ACE-Step/Ace-Step1.5",
            quality = 8.0, effort = 40.0, options = mapOf("family" to "ace_step", "task" to "gen", "request.use_cot_caption" to "false"), sings = true,
        ),
        MediaModel(
            id = "stable-audio-3-sfx", name = "Stable Audio 3 Small SFX", description = "Game and app sounds.", kinds = listOf(EFFECT),
            files = listOf(MediaFile("model", AUDIO, "Stable-Audio-3-Small-SFX-GGUF/stable-audio-3-small-sfx-q8_0.gguf", 1_683_576_512L)),
            minRamMb = 5_120, license = STABILITY, licenseUrl = STABILITY_URL,
            quality = 6.0, effort = 4.0, options = mapOf("family" to "stable_audio", "task" to "gen"),
        ),
        MediaModel(
            id = "moss-soundeffect-2", name = "MOSS SoundEffect 2", description = "More realistic sounds. Slow.", kinds = listOf(EFFECT),
            files = listOf(MediaFile("model", AUDIO, "MOSS-SoundEffect-v2-GGUF/moss-soundeffect-v2-q8_0.gguf", 4_001_175_520L)),
            minRamMb = 9_216, license = APACHE, licenseUrl = "https://huggingface.co/OpenMOSS-Team/MOSS-SoundEffect-v2.0",
            quality = 8.0, effort = 60.0, options = mapOf("family" to "moss_soundeffect", "task" to "gen"),
        ),
    )

    val fileNames: Set<String> = models.flatMap { model -> model.files.map { it.name } }.toSet()
}
