package com.coding.assistant.ui.components

import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind

enum class ModelCategory(val label: Int, val kinds: List<MediaKind>) {
    CODING(R.string.models_coding, emptyList()),
    IMAGE(R.string.media_image, listOf(MediaKind.IMAGE)),
    VIDEO(R.string.media_video, listOf(MediaKind.VIDEO)),
    AUDIO(R.string.models_audio, listOf(MediaKind.SPEECH, MediaKind.MUSIC, MediaKind.EFFECT));

    companion object {
        fun of(kind: MediaKind): ModelCategory = entries.first { kind in it.kinds }

        fun available(kinds: List<MediaKind>): List<ModelCategory> = entries.filter { it == CODING || it.kinds.any(kinds::contains) }
    }
}
