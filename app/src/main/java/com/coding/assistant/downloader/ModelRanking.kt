package com.coding.assistant.downloader

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

enum class RankGoal(val ability: Double, val versatility: Double, val targetSpeed: Double, val whenSlower: Double, val whenFaster: Double) {
    BEST(ability = 1.0, versatility = 0.4, targetSpeed = 20.0, whenSlower = 2.0, whenFaster = 0.5),
    FASTEST(ability = 0.35, versatility = 0.0, targetSpeed = 60.0, whenSlower = 1.0, whenFaster = 0.25),
    CAPABLE(ability = 1.0, versatility = 0.0, targetSpeed = 5.0, whenSlower = 1.5, whenFaster = 0.05),
}

data class Chip(val ramMb: Int, val npu: Boolean = false, val speeds: SpeedProfile = SpeedProfile()) {
    fun canRun(model: CatalogModel) = ramMb >= model.minRamMb

    fun holds(model: CatalogModel): Boolean {
        val sizeMb = model.fileSizeBytes / MB
        return sizeMb + COMPUTE_MB + min(COMPUTE_MB, sizeMb * CONTEXT_SHARE) <= ramMb * SAFE_SHARE
    }

    fun usesNpu(model: CatalogModel) = npu && holds(model)

    fun speedOf(model: CatalogModel): Speed? {
        val speed = speeds.speedOf(model) ?: return null
        return if (speed.measured || !npu || holds(model)) speed else speed.copy(tokensPerSecond = speed.tokensPerSecond * CPU_SHARE)
    }

    private companion object {
        const val MB = 1024.0 * 1024.0
        const val COMPUTE_MB = 640.0
        const val CONTEXT_SHARE = 0.15
        const val SAFE_SHARE = 0.56
        const val CPU_SHARE = 0.55
    }
}

object ModelRanking {
    private val coder = Regex("coder|code|devstral|swe", RegexOption.IGNORE_CASE)
    private val variant = Regex("""[-_](?:gguf|it|instruct|chat|qat|mobile|mxfp4|q\d(?:_\w+)?)(?=[-_]|$)""")
    private val unmeasured = SpeedProfile(memoryGbPerSecond = 40.0)
    private const val DAYS_PER_YEAR = 365.0
    private const val GAIN_PER_YEAR = 1.5
    private const val ADOPTION = 0.5
    private const val CODING = 0.6
    private const val UNPROVEN = -0.8
    private const val DEPENDABLE_BILLIONS = 0.7
    private const val TINY = 2.5
    private const val MIN_COMPARED = 3
    private const val ABILITY_PER_LOGIT = 2.0
    private const val MAX_CORRECTION = 2.0
    private const val TOO_BIG = -100.0
    private const val CROWDED = -6.0

    fun scores(models: List<CatalogModel>, chip: Chip, goal: RankGoal, facts: Map<String, ModelFacts> = emptyMap()): Map<String, Double> {
        val ability = abilities(models, facts)
        val known = if (chip.speeds.runs.isEmpty() && chip.speeds.memoryGbPerSecond <= 0) chip.copy(speeds = unmeasured) else chip
        return models.associate { model ->
            val speed = known.speedOf(model)?.tokensPerSecond ?: goal.targetSpeed
            val pace = log2(speed / goal.targetSpeed).let { it * if (it < 0) goal.whenSlower else goal.whenFaster }
            val versatile = if (model.mmprojFile != null) goal.versatility else 0.0
            val fit = if (!chip.canRun(model)) TOO_BIG else if (!chip.holds(model)) CROWDED else 0.0
            model.id to ability.getValue(model.id) * goal.ability + pace + versatile + fit
        }
    }

    fun sorted(models: List<CatalogModel>, chip: Chip, goal: RankGoal, facts: Map<String, ModelFacts> = emptyMap()): List<CatalogModel> {
        val scores = scores(models, chip, goal, facts)
        return models.sortedByDescending { scores.getValue(it.id) }
    }

    fun best(models: List<CatalogModel>, chip: Chip, facts: Map<String, ModelFacts> = emptyMap()): CatalogModel =
        sorted(models, chip, RankGoal.BEST, facts).firstOrNull(chip::canRun) ?: models.minBy { it.minRamMb }

    fun shortlist(models: List<CatalogModel>, chip: Chip, perGoal: Int): List<CatalogModel> =
        RankGoal.entries.flatMap { sorted(models, chip, it).take(perGoal) }.distinctBy { it.id }

    private fun abilities(models: List<CatalogModel>, facts: Map<String, ModelFacts>): Map<String, Double> {
        val expected = models.associate { it.id to expectedAbility(it, facts[it.id]) + if (facts.isNotEmpty() && facts[it.id]?.scores.isNullOrEmpty()) UNPROVEN else 0.0 }
        val shown = HashMap<String, MutableList<Pair<Double, Double>>>()
        for (benchmark in Benchmark.entries) {
            val results = models.mapNotNull { model -> facts[model.id]?.scores?.get(benchmark)?.let { model.id to logit(it) } }
            if (results.size < MIN_COMPARED) continue
            val usualResult = results.map { it.second }.average()
            val usualAbility = results.map { expected.getValue(it.first) }.average()
            for ((id, result) in results) {
                val gap = usualAbility + (result - usualResult) * ABILITY_PER_LOGIT - expected.getValue(id)
                shown.getOrPut(id) { ArrayList() } += gap.coerceIn(-MAX_CORRECTION, MAX_CORRECTION) to if (benchmark.coding) 1.0 else 0.4
            }
        }
        return expected.mapValues { (id, value) ->
            val gaps = shown[id] ?: return@mapValues value
            val weight = gaps.sumOf { it.second }
            value + gaps.sumOf { it.first * it.second } / (weight + 1.0)
        }
    }

    private fun expectedAbility(model: CatalogModel, facts: ModelFacts?): Double {
        val total = model.billions.coerceAtLeast(0.1)
        val active = model.activeBillions.coerceIn(0.1, total)
        val coding = if (facts?.madeForCode == true || coder.containsMatchIn(model.name)) CODING else 0.0
        val tiny = TINY * log2(min(total / DEPENDABLE_BILLIONS, 1.0))
        return log2(sqrt(total * active)) + tiny + GAIN_PER_YEAR * years(model.released) + ADOPTION * log10(model.downloads + 1.0) + coding
    }

    private fun logit(percent: Double): Double = (percent / 100).coerceIn(0.01, 0.99).let { ln(it / (1 - it)) }

    fun merge(first: List<CatalogModel>, second: List<CatalogModel>): List<CatalogModel> {
        val downloads = second.groupBy { baseName(it.hfRepo) }.mapValues { (_, same) -> same.maxOf { it.downloads } }
        return (first + second).distinctBy { it.id }.distinctBy { it.fileName.lowercase() }.distinctBy { baseName(it.hfRepo) }
            .map { it.copy(downloads = maxOf(it.downloads, downloads[baseName(it.hfRepo)] ?: 0)) }
    }

    fun baseName(repo: String): String {
        val name = repo.substringAfterLast('/').lowercase()
        return name.replace(variant, "")
    }

    private fun years(date: String): Double {
        val parts = date.split('-').mapNotNull { it.toIntOrNull() }
        if (parts.size < 3) return 0.0
        return parts[0] - 2024 + ((parts[1] - 1) * 30.4 + parts[2]) / DAYS_PER_YEAR
    }

    private fun log2(value: Double) = ln(value) / ln(2.0)
}
