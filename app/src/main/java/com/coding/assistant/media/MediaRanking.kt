package com.coding.assistant.media

import com.coding.assistant.agent.MediaKind
import com.coding.assistant.downloader.RankGoal
import kotlin.math.sqrt

object MediaRanking {
    private const val TOO_BIG = -1_000.0

    private fun estimate(model: MediaModel) = model.effort * SECONDS_PER_EFFORT

    private fun wait(model: MediaModel, seconds: Map<String, Double>): Double = seconds[model.id] ?: run {
        val ratios = MediaCatalog.models.filter { it.library == model.library }.mapNotNull { known -> seconds[known.id]?.div(estimate(known)) }.sorted()
        estimate(model) * (ratios.getOrNull(ratios.size / 2) ?: 1.0)
    }

    private fun score(model: MediaModel, ramMb: Int, goal: RankGoal, seconds: Map<String, Double>): Double {
        val wait = sqrt(wait(model, seconds)) * PATIENCE
        val value = when (goal) {
            RankGoal.BEST -> model.quality - wait
            RankGoal.FASTEST -> -wait
            RankGoal.CAPABLE -> model.quality
        }
        return if (fits(model, ramMb)) value else value + TOO_BIG
    }

    fun fits(model: MediaModel, ramMb: Int): Boolean = ramMb >= model.minRamMb

    fun sorted(kind: MediaKind, ramMb: Int, goal: RankGoal, seconds: Map<String, Double> = emptyMap()): List<MediaModel> =
        MediaCatalog.models.filter { kind in it.kinds }.sortedByDescending { score(it, ramMb, goal, seconds) }

    fun suited(kind: MediaKind, ramMb: Int, sung: Boolean, seconds: Map<String, Double> = emptyMap()): List<MediaModel> {
        val fitting = sorted(kind, ramMb, RankGoal.BEST, seconds).filter { fits(it, ramMb) }
        return if (sung) fitting.filter { it.sings }.ifEmpty { fitting } else fitting
    }

    fun choose(
        kind: MediaKind, ramMb: Int, installed: (MediaModel) -> Boolean, preferred: String?, seconds: Map<String, Double> = emptyMap(), sung: Boolean = false,
    ): MediaModel? {
        val ready = suited(kind, ramMb, sung, seconds).filter(installed)
        return ready.firstOrNull { it.id == preferred } ?: ready.firstOrNull()
    }

    private const val SECONDS_PER_EFFORT = 4.0
    private const val PATIENCE = 0.4
}
