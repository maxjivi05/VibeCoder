package com.coding.assistant.downloader

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

object ModelRanking {
    private val coder = Regex("coder|code|devstral|swe", RegexOption.IGNORE_CASE)
    private val variant = Regex("""[-_](?:gguf|it|instruct|chat|qat|mobile|mxfp4|q\d(?:_\w+)?)(?=[-_]|$)""")
    private const val COMFORTABLE_SHARE = 0.5
    private const val DAYS_PER_YEAR = 365.0

    fun score(model: CatalogModel, ramMb: Int): Double {
        val total = model.billions.coerceAtLeast(0.1)
        val active = model.activeBillions.coerceIn(0.1, total)
        val ability = log2(sqrt(total * active))
        val slowness = if (active > 4) 0.5 * log2(active / 4) else 0.0
        val coding = if (coder.containsMatchIn(model.name)) 1.0 else 0.0
        val adoption = 0.8 * log10(model.downloads + 1.0)
        val sizeMb = model.fileSizeBytes / (1024.0 * 1024.0)
        val fit = when {
            ramMb < model.minRamMb -> -100.0
            sizeMb > ramMb * COMFORTABLE_SHARE -> -3.0
            else -> 0.0
        }
        return ability + years(model.released) + coding + adoption - slowness + fit
    }

    fun sorted(models: List<CatalogModel>, ramMb: Int): List<CatalogModel> = models.sortedByDescending { score(it, ramMb) }

    fun best(models: List<CatalogModel>, ramMb: Int): CatalogModel =
        models.filter { it.minRamMb <= ramMb }.maxByOrNull { score(it, ramMb) } ?: models.minBy { it.minRamMb }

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
