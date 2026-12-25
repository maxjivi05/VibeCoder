package com.coding.assistant.media

import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

data class MediaPlan(val options: Map<String, String>, val width: Int = 0, val height: Int = 0, val fps: Int = 0) {
    companion object {
        const val MAX_SIDE = 2_048
        private const val CLIP_SECONDS = 5

        fun of(model: MediaModel, request: MediaRequest, paths: Map<String, String>, side: Int = model.side): MediaPlan {
            val base = model.options + paths + ("prompt" to request.prompt)
            return when (request.kind) {
                MediaKind.IMAGE -> {
                    val (width, height) = canvas(side, request, 1.0, 64)
                    val asked = request.width > 0 && request.height > 0
                    MediaPlan(
                        base + size(width, height),
                        if (asked) request.width.coerceAtMost(MAX_SIDE) else width, if (asked) request.height.coerceAtMost(MAX_SIDE) else height,
                    )
                }
                MediaKind.VIDEO -> {
                    val (width, height) = canvas(side, request, 5.0 / 3.0, 32)
                    val seconds = if (request.seconds > 0) request.seconds.coerceAtMost(CLIP_SECONDS) else 2
                    MediaPlan(
                        base + size(width, height) + mapOf("video" to "1", "frames" to "${seconds * model.fps + 1}", "fps" to "${model.fps}"),
                        width, height, model.fps,
                    )
                }
                MediaKind.SPEECH -> MediaPlan(base + seed() + mapOf("language" to language(model, request), "request.voice_id" to voice(model, request)))
                MediaKind.MUSIC -> MediaPlan(base + seed() + length(request, 30, 120) + lyrics(model, request))
                MediaKind.EFFECT -> MediaPlan(base + seed() + length(request, 4, 30))
            }
        }

        private fun seed() = mapOf("request.seed" to "${Random.nextInt(Int.MAX_VALUE)}")

        private fun language(model: MediaModel, request: MediaRequest) =
            request.language.trim().lowercase().substringBefore('-').substringBefore('_').takeIf { it in model.languages } ?: model.anyLanguage

        private fun voice(model: MediaModel, request: MediaRequest) =
            model.voices[request.voice.trim().lowercase()] ?: model.voices.getValue(MediaRequest.FEMALE)

        private fun lyrics(model: MediaModel, request: MediaRequest) =
            if (model.sings && request.lyrics.isNotBlank()) mapOf("request.lyrics" to request.lyrics) else emptyMap()

        private fun size(width: Int, height: Int) = mapOf("width" to "$width", "height" to "$height")

        private fun length(request: MediaRequest, usual: Int, most: Int) =
            "request.duration_sec" to "${if (request.seconds > 0) request.seconds.coerceAtMost(most) else usual}"

        private fun canvas(side: Int, request: MediaRequest, usual: Double, step: Int): Pair<Int, Int> {
            val shape = (if (request.width > 0 && request.height > 0) request.width.toDouble() / request.height else usual).coerceIn(0.5, 2.0)
            val area = if (usual == 1.0) side.toDouble() * side else side * side / usual
            fun fit(value: Double) = ((value / step).roundToInt() * step).coerceAtLeast(step)
            return fit(sqrt(area * shape)) to fit(sqrt(area / shape))
        }
    }
}
