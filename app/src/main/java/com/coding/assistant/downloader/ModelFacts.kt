package com.coding.assistant.downloader

import com.coding.assistant.net.Web
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException

enum class Benchmark(val title: String, val coding: Boolean, val datasets: List<String>, val task: Regex, val row: Regex) {
    SWE_VERIFIED(
        "SWE-bench Verified", true, listOf("SWE-bench/SWE-bench_Verified"), Regex(".*"), Regex("""\bswe[- ]?(?:bench)?[- ]verified\b"""),
    ),
    SWE_PRO("SWE-bench Pro", true, listOf("ScaleAI/SWE-bench_Pro"), Regex("swe_bench_pro"), Regex("""\bswe[- ]?(?:bench)?[- ]pro\b""")),
    TERMINAL(
        "Terminal-Bench 2", true, listOf("harborframework/terminal-bench-2.1", "harborframework/terminal-bench-2.0"), Regex(".*"),
        Regex("""\bterminal[- ]?bench[- ]v?2(?:\.\d)?\b"""),
    ),
    LIVE_CODE("LiveCodeBench", true, emptyList(), Regex(".*"), Regex("""\blivecodebench\b""")),
    GPQA("GPQA Diamond", false, listOf("Idavidrein/gpqa"), Regex("diamond"), Regex("""\bgpqa\b""")),
    MMLU_PRO("MMLU-Pro", false, listOf("TIGER-Lab/MMLU-Pro"), Regex(".*"), Regex("""\bmmlu[- ]pro\b""")),
    MMMU_PRO("MMMU-Pro", false, listOf("MMMU/MMMU_Pro"), Regex("mmmu_pro.*"), Regex("""\bmmmu[- ]pro\b""")),
}

@Serializable
data class ModelFacts(
    val scores: Map<Benchmark, Double> = emptyMap(),
    val madeForCode: Boolean = false,
    val hearsAudio: Boolean = false,
)

class ModelFactFinder(private val web: Web) {
    @Serializable
    data class Info(
        val id: String = "",
        val tags: List<String> = emptyList(),
        @SerialName("pipeline_tag") val pipeline: String? = null,
        val cardData: Card? = null,
        val evalResults: List<Result> = emptyList(),
    )

    @Serializable
    data class Card(@SerialName("base_model") val base: JsonElement? = null)

    @Serializable
    data class Result(val data: Data? = null)

    @Serializable
    data class Data(val dataset: Dataset? = null, val value: JsonElement? = null, val notes: String? = null)

    @Serializable
    data class Dataset(val id: String = "", @SerialName("task_id") val task: String? = null)

    private val slots = Semaphore(4)

    suspend fun find(models: List<CatalogModel>): Map<String, ModelFacts> = coroutineScope {
        models.filterNot { it.imported }
            .map { model -> async { slots.withPermit { runCatchingIo { model.id to factsFor(model.hfRepo) } } } }
            .awaitAll().filterNotNull().toMap()
    }

    private suspend fun factsFor(repo: String): ModelFacts {
        var info = info(repo)
        for (hop in 0 until MAX_HOPS) {
            val base = baseOf(info)?.takeIf { hop == 0 || repackaged.containsMatchIn(info.id) } ?: break
            info = runCatchingIo { info(base) } ?: break
        }
        val card = runCatchingIo { fetch("https://huggingface.co/${info.id}/raw/main/README.md", "text/plain") }.orEmpty()
        return ModelFacts(
            scores = scoresIn(card, info.id.substringAfter('/')) + scoresIn(info.evalResults),
            madeForCode = coder.containsMatchIn(info.id) || info.tags.any { it.lowercase() in codeTags },
            hearsAudio = info.pipeline == "any-to-any" || "audio-text-to-text" in info.tags,
        )
    }

    private suspend fun info(repo: String): Info {
        val expand = listOf("tags", "pipeline_tag", "cardData", "evalResults").joinToString("&") { "expand%5B%5D=$it" }
        return try {
            Web.json.decodeFromString<Info>(fetch("https://huggingface.co/api/models/$repo?$expand", "application/json"))
        } catch (e: IllegalArgumentException) {
            throw IOException("Unreadable reply", e)
        }
    }

    private suspend fun fetch(url: String, accept: String): String {
        val page = web.fetch(url, accept = accept)
        if (page.code != 200) throw IOException("HTTP ${page.code}")
        return page.body
    }

    private suspend fun <T> runCatchingIo(block: suspend () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    }

    companion object {
        private const val MAX_HOPS = 3
        private val repoId = Regex("""[\w.-]+/[\w.-]+""")
        private val repackaged = Regex("""gguf|unquantized|[-_](?:qat|fp8|awq|gptq|bnb|mlx)(?=[-_]|$)""", RegexOption.IGNORE_CASE)
        private val coder = Regex("""coder|devstral""", RegexOption.IGNORE_CASE)
        private val codeTags = setOf("code", "coding")
        private val htmlTable = Regex("""<table.*?</table>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val htmlRow = Regex("""<tr.*?</tr>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val htmlCell = Regex("""<t[hd][^>]*>(.*?)</t[hd]>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val tag = Regex("<[^>]+>")
        private val space = Regex("""\s+""")
        private val number = Regex("""(\d{1,3}(?:\.\d+)?)\s*%?""")
        private val nameToken = Regex("""[a-z]+\d*(?:\.\d+)?[a-z]*|\d+(?:\.\d+)?[a-z]*""")
        private val chatSuffix = setOf("it", "chat")

        fun baseOf(info: Info): String? {
            val base = info.cardData?.base
            val first = if (base is JsonArray) base.firstOrNull() else base
            return (first as? JsonPrimitive)?.contentOrNull?.takeIf { repoId.matches(it) && it != info.id }
        }

        fun scoresIn(results: List<Result>): Map<Benchmark, Double> = Benchmark.entries.mapNotNull { benchmark ->
            results.mapNotNull { it.data }
                .filter { it.dataset?.id in benchmark.datasets && benchmark.task.matches(it.dataset?.task.orEmpty().lowercase()) }
                .filterNot { "with tools" in it.notes.orEmpty().lowercase() }
                .mapNotNull { (it.value as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf(::plausible) }
                .maxOrNull()?.let { benchmark to it }
        }.toMap()

        fun scoresIn(card: String, model: String): Map<Benchmark, Double> {
            val found = LinkedHashMap<Benchmark, Double>()
            for (table in tablesIn(card)) {
                val column = columnOf(table.first(), model) ?: continue
                for (row in table.drop(1).filter { it.size == table.first().size }) {
                    val label = row.take(column).joinToString(" ").lowercase()
                    val benchmark = Benchmark.entries.firstOrNull { it.row.containsMatchIn(label) } ?: continue
                    val value = number.matchEntire(row[column])?.groupValues?.get(1)?.toDouble()?.takeIf(::plausible) ?: continue
                    found.putIfAbsent(benchmark, value)
                }
            }
            return found
        }

        private fun plausible(value: Double) = value > 1.0 && value <= 100.0

        private fun tablesIn(card: String): List<List<List<String>>> {
            val html = htmlTable.findAll(card).map { table ->
                htmlRow.findAll(table.value).map { row -> htmlCell.findAll(row.value).map { plain(it.groupValues[1]) }.toList() }.toList()
            }
            val markdown = ArrayList<List<List<String>>>()
            var rows = ArrayList<List<String>>()
            for (line in card.lineSequence().map { it.trim() } + "") {
                if (line.startsWith("|")) {
                    rows += line.removePrefix("|").removeSuffix("|").split('|').map(::plain)
                } else if (rows.isNotEmpty()) {
                    markdown += rows
                    rows = ArrayList()
                }
            }
            return (html.toList() + markdown).filter { it.size > 1 }
        }

        private fun plain(cell: String) = cell.replace(tag, " ").replace("*", "").replace("&nbsp;", " ").replace(space, " ").trim()

        private fun tokens(name: String) = nameToken.findAll(name.lowercase()).map { it.value }.toSet() - chatSuffix

        private fun columnOf(header: List<String>, model: String): Int? {
            val wanted = tokens(model)
            val matches = header.withIndex().drop(1)
                .map { it.index to tokens(it.value) }
                .filter { (_, have) -> have.containsAll(wanted) }
            val fewest = matches.minOfOrNull { it.second.size } ?: return null
            return matches.filter { it.second.size == fewest }.singleOrNull()?.first
        }
    }
}
