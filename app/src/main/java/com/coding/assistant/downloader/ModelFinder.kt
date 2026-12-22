package com.coding.assistant.downloader

import com.coding.assistant.ai.ChatTemplates
import com.coding.assistant.net.Web
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.io.File
import java.io.IOException
import java.io.InputStream

@Serializable
data class Catalog(
    val models: List<CatalogModel> = emptyList(),
    val scannedAt: Long = 0L,
    val unsupported: Int = 0,
    val error: String? = null,
    val facts: Map<String, ModelFacts> = emptyMap(),
    val factsAt: Long = 0L,
)

class ModelFinder(private val web: Web, private val runtime: File) {
    @Serializable
    data class Repo(
        val id: String,
        val createdAt: String = "",
        val downloads: Long = 0L,
        val gated: JsonElement = JsonNull,
        val gguf: Gguf? = null,
        val siblings: List<Sibling> = emptyList(),
        val cardData: Card? = null,
    )

    @Serializable
    data class Gguf(val total: Long = 0L, val architecture: String = "", @SerialName("chat_template") val template: String = "")

    @Serializable
    data class Sibling(val rfilename: String)

    @Serializable
    data class Card(val license: JsonElement = JsonNull)

    @Serializable
    data class RepoFile(val path: String, val size: Long = 0L)

    private val slots = Semaphore(4)

    suspend fun find(ramMb: Int): Catalog = coroutineScope {
        val architectures = withContext(Dispatchers.IO) { runtime.inputStream().use(::namesIn) }
        val replies = PUBLISHERS.flatMap { publisher -> SORTS.map { publisher to it } }
            .map { (publisher, sort) -> async { runCatching { slots.withPermit { list(publisher, sort) } } } }
            .awaitAll()
        val repos = replies.flatMap { it.getOrDefault(emptyList()) }
        if (repos.isEmpty()) throw replies.firstNotNullOfOrNull { it.exceptionOrNull() } as? IOException ?: IOException("No reply")

        val fitting = candidates(repos).filter { it.second.minRamMb <= ramMb }
        val (usable, unsupported) = fitting.partition { it.first in architectures }
        val chosen = ModelRanking.sorted(usable.map { it.second }, ramMb).take(LIMIT)
        val sized = chosen.map { model -> async { runCatching { slots.withPermit { withSizes(model) } }.getOrNull() } }
            .awaitAll().filterNotNull()
        Catalog(sized, unsupported = unsupported.size)
    }

    private suspend fun list(publisher: String, sort: String): List<Repo> {
        val fields = listOf("gguf", "siblings", "createdAt", "downloads", "gated", "cardData")
        val expand = fields.joinToString("") { "&expand%5B%5D=$it" }
        return get("$API?author=$publisher&filter=gguf&sort=$sort&direction=-1&limit=$PAGE$expand")
    }

    private suspend fun withSizes(model: CatalogModel): CatalogModel? {
        val files = get<List<RepoFile>>("$API/${model.hfRepo}/tree/main").associate { it.path to it.size }
        val size = files[model.fileName]?.takeIf { it > model.fileSizeBytes / 2 } ?: return null
        return model.copy(
            fileSizeBytes = size,
            minRamMb = minRam(size),
            mmprojSizeBytes = model.mmprojSource?.let(files::get) ?: 0L,
        )
    }

    private suspend inline fun <reified T> get(url: String): T {
        val page = web.fetch(url, accept = "application/json", maxBytes = MAX_REPLY)
        if (page.code != 200) throw IOException("HTTP ${page.code}")
        if (page.truncated) throw IOException("The reply was too large")
        return try {
            Web.json.decodeFromString<T>(page.body)
        } catch (e: IllegalArgumentException) {
            throw IOException("Unreadable reply", e)
        }
    }

    companion object {
        private const val API = "https://huggingface.co/api/models"
        private const val PAGE = 60
        private const val LIMIT = 24
        private const val MAX_REPLY = 12 * 1024 * 1024
        private const val RAM_OVERHEAD_MB = 2200
        private const val BYTES_PER_PARAMETER = 0.6
        private val PUBLISHERS = listOf("google", "Qwen", "ggml-org", "unsloth", "bartowski")
        private val SORTS = listOf("createdAt", "downloads")
        private val QUANTS = listOf("Q4_0", "MXFP4", "Q4_K_M", "Q4_K_XL", "Q4_K_S")
        private val repoId = Regex("""[\w.-]+/[\w.-]+""")
        private val safeFile = Regex("""[\w.+-]+\.gguf""")
        private val skippedFile = Regex("""mmproj|imatrix|-of-\d|mtp|draft|dflash|eagle""", RegexOption.IGNORE_CASE)
        private val skippedRepo = Regex(
            """(?:^|[-_/.])(?:base|pt|mtp|draft|dflash|eagle\d*|embed\w*|rerank\w*|guard\w*|ocr|reward|testing|vision|vl|tts|asr|image|video|gui|safety|assistant|uncensored|abliterated)(?=[-_.]|$)""",
            RegexOption.IGNORE_CASE,
        )
        private val size = Regex("""(?:^|[-_])(E)?(\d+(?:\.\d+)?)([BMT])(?=[-_]|$)""", RegexOption.IGNORE_CASE)
        private val activeSize = Regex("""[-_]A(\d+(?:\.\d+)?)B(?=[-_]|$)""", RegexOption.IGNORE_CASE)
        private val nameNoise = Regex("""[-_](?:gguf|it|qat.*|q\d_\w+)(?=[-_]|$)""", RegexOption.IGNORE_CASE)

        fun minRam(bytes: Long): Int = (bytes / (1024 * 1024)).toInt() + RAM_OVERHEAD_MB

        fun namesIn(input: InputStream): Set<String> {
            val names = HashSet<String>()
            val current = StringBuilder()
            var clean = false
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n == -1) return names
                for (i in 0 until n) {
                    val c = buffer[i].toInt().toChar()
                    when {
                        c == '\u0000' -> {
                            if (clean && current.length >= 2) names += current.toString()
                            current.setLength(0)
                            clean = true
                        }
                        c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' -> if (current.length < 48) current.append(c) else clean = false
                        else -> clean = false
                    }
                }
            }
        }

        fun candidates(repos: List<Repo>): List<Pair<String, CatalogModel>> =
            repos.distinctBy { it.id }
                .mapNotNull { repo -> toModel(repo)?.let { repo.gguf!!.architecture to it } }
                .groupBy { ModelRanking.baseName(it.second.hfRepo) }
                .values.map { group ->
                    val preferred = group.minWith(
                        compareBy({ QUANTS.indexOf(it.second.quantization) }, { PUBLISHERS.indexOf(it.second.hfRepo.substringBefore('/')) }),
                    )
                    val first = group.map { it.second.released }.filter { it.isNotEmpty() }.minOrNull().orEmpty()
                    preferred.first to preferred.second.copy(released = first, downloads = group.maxOf { it.second.downloads })
                }

        private fun toModel(repo: Repo): CatalogModel? {
            val gguf = repo.gguf ?: return null
            val name = repo.id.substringAfter('/')
            val open = repo.gated == JsonNull || repo.gated.toString() == "false"
            if (!open || !repoId.matches(repo.id) || skippedRepo.containsMatchIn(name)) return null
            if (repo.id.startsWith("bartowski/") && '_' in name) return null
            if ("tools" !in gguf.template || !ChatTemplates.canRender(gguf.architecture, gguf.template)) return null

            val files = repo.siblings.map { it.rfilename }.filter(safeFile::matches)
            val (quant, file) = QUANTS.firstNotNullOfOrNull { quant ->
                files.firstOrNull { !skippedFile.containsMatchIn(it) && Regex("""[-_.]$quant[-_.]""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                    ?.let { quant to it }
            } ?: return null
            val projector = files.filter { "mmproj" in it.lowercase() }
                .let { list -> list.firstOrNull { "-f16" in it.lowercase() } ?: list.firstOrNull() }

            val declared = size.find(name)
            val billions = when (declared?.groupValues?.get(3)?.uppercase()) {
                "B" -> declared.groupValues[2].toDouble()
                "M" -> declared.groupValues[2].toDouble() / 1000
                else -> gguf.total / 1e9
            }
            if (billions <= 0.0) return null
            val estimate = (gguf.total * BYTES_PER_PARAMETER).toLong()
            val title = name.replace(nameNoise, "").replace('-', ' ').replace('_', ' ').trim()
            return CatalogModel(
                id = "hf:${repo.id}",
                name = title.replaceFirstChar { it.uppercase() },
                family = title.takeWhile { it.isLetter() }.replaceFirstChar { it.uppercase() },
                description = "",
                hfRepo = repo.id,
                fileName = file,
                parameterCount = declared?.value?.trim('-', '_').orEmpty(),
                quantization = quant,
                fileSizeBytes = estimate,
                minRamMb = minRam(estimate),
                license = repo.cardData?.license?.toString()?.trim('"')?.takeIf { it != "null" }.orEmpty(),
                mmprojFile = projector?.let { "${file.removeSuffix(".gguf")}.mmproj.gguf" },
                mmprojSource = projector,
                released = repo.createdAt.take(10),
                downloads = repo.downloads,
                billions = billions,
                activeBillions = activeSize.find(name)?.groupValues?.get(1)?.toDouble()?.coerceAtMost(billions) ?: billions,
            )
        }
    }
}
