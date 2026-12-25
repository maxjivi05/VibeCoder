package com.coding.assistant.skills

import com.coding.assistant.SafeDelete
import com.coding.assistant.downloader.ModelDownloader
import com.coding.assistant.logs.AppArchive
import com.coding.assistant.logs.LineRule
import com.coding.assistant.logs.LogArchive
import com.coding.assistant.logs.LogPack
import com.coding.assistant.net.Web
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

@Serializable
data class SkillSet(
    val id: String,
    val name: String,
    val description: String,
    val version: Int = 0,
    val format: Int = SkillSets.FORMAT,
    val mention: String = "",
    val files: List<String> = emptyList(),
    val lines: List<String> = emptyList(),
    val url: String = "",
    val bytes: Long = 0,
    val sha256: String = "",
) {
    private val mentionRule by lazy { mention.takeIf { it.isNotEmpty() }?.toRegex(RegexOption.IGNORE_CASE) }
    private val fileRules by lazy { files.map { it.toRegex(RegexOption.IGNORE_CASE) } }
    private val lineRules by lazy { lines.map(::LineRule) }

    fun isMentioned(text: String): Boolean = mentionRule?.containsMatchIn(text) == true

    fun ownsLog(name: String, start: List<String>): Boolean =
        fileRules.any { it.containsMatchIn(name) } || start.any { line -> lineRules.any { it.matches(line, line.lowercase()) } }
}

class SkillSets(
    private val folder: File,
    private val cache: File,
    private val scope: CoroutineScope,
    private val fetch: suspend (url: String) -> String,
    private val download: suspend (set: SkillSet, target: File, onProgress: (bytes: Long) -> Unit) -> Unit,
) {
    constructor(folder: File, cache: File, scope: CoroutineScope, web: Web, downloader: ModelDownloader = ModelDownloader()) : this(
        folder, cache, scope,
        { url -> web.fetch(url, accept = "application/json,*/*;q=0.5").also { if (it.code != 200) throw IOException("HTTP ${it.code}") }.body },
        { set, target, onProgress -> downloader.downloadWithRetries(set.url, target, { bytes, _ -> onProgress(bytes) }, {}, ModelDownloader.Remote(set.bytes, set.sha256)) },
    )

    @Serializable
    private data class Catalog(val sets: List<SkillSet> = emptyList())

    data class Entry(val set: SkillSet, val installed: Int? = null, val progress: Float? = null, val error: String? = null) {
        val hasUpdate: Boolean get() = installed != null && set.version > installed
        val canDownload: Boolean get() = set.url.isNotEmpty() && (installed == null || hasUpdate)
    }

    private class Loaded(val set: SkillSet, val folder: File, val skills: List<Skill>) {
        private val logs = File(folder, LOGS).takeIf { it.isFile }
        val pack: LogPack? by lazy { logs?.let { runCatching { LogPack.parse(it.readText()) }.getOrNull() } }
        val complete: Boolean get() = logs == null || pack != null
    }

    @Volatile private var loaded: List<Loaded> = emptyList()
    @Volatile private var catalog: List<SkillSet> = emptyList()
    @Volatile private var checkedAt = 0L
    @Volatile private var triedAt = 0L
    private val declined = HashSet<String>()
    private val jobs = HashMap<String, Job>()
    private val asking = Mutex()
    private var answer: CompletableDeferred<Boolean>? = null

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries
    private val _offer = MutableStateFlow<String?>(null)
    val offer: StateFlow<String?> = _offer
    var onChange: () -> Unit = {}

    val skills: List<Skill> get() = loaded.flatMap { it.skills }
    val packs: List<LogPack> get() = loaded.mapNotNull { it.pack }

    init {
        catalog = runCatching { parse(File(folder, CATALOG).readText()) }.getOrDefault(emptyList())
        load()
    }

    fun archiveOf(pack: LogPack): AppArchive? =
        loaded.firstOrNull { it.pack === pack || it.pack?.name == pack.name }?.let { File(it.folder, pack.archive) }?.takeIf { pack.archive.isNotEmpty() && it.isFile }?.let { AppArchive.parse(it.readText()) }

    private fun parse(text: String): List<SkillSet> = Web.json.decodeFromString<Catalog>(text).sets.filter { it.format <= FORMAT && plainId.matches(it.id) }

    private fun read(dir: File): Loaded? = runCatching {
        val set = Web.json.decodeFromString<SkillSet>(File(dir, ABOUT).readText())
        val skills = File(dir, SKILLS).listFiles().orEmpty().filter { it.extension == "md" }.sortedBy { it.name }
            .mapNotNull { Skill.parse(it.nameWithoutExtension, it.readText())?.copy(builtIn = true, set = set.name) }
        if (skills.isEmpty() || set.format > FORMAT || !plainId.matches(set.id)) return null
        Loaded(set, dir, skills)
    }.getOrNull()

    private fun load() {
        loaded = folder.listFiles().orEmpty().filter { it.isDirectory && plainId.matches(it.name) }.sortedBy { it.name }.mapNotNull(::read)
        publish()
    }

    private fun publish() = _entries.update { before ->
        val known = catalog.map { it.id }.toSet()
        val have = loaded.associate { it.set.id to it.set }
        (catalog + have.values.filter { it.id !in known }).map { set ->
            val old = before.firstOrNull { it.set.id == set.id }
            Entry(set, have[set.id]?.version, old?.progress, old?.error)
        }
    }

    suspend fun refresh(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - checkedAt < FRESH_MS || now - triedAt < RETRY_MS)) return
        triedAt = now
        try {
            val text = fetch(CATALOG_URL)
            catalog = parse(text)
            checkedAt = now
            withContext(Dispatchers.IO) {
                folder.mkdirs()
                File(folder, CATALOG).writeText(text)
            }
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
    }

    suspend fun suggest(fits: (SkillSet) -> Boolean): Boolean = asking.withLock {
        withTimeoutOrNull(CHECK_MS) { refresh() }
        val entry = _entries.value.firstOrNull { it.canDownload && keyOf(it) !in declined && fits(it.set) } ?: return false
        val reply = CompletableDeferred<Boolean>()
        answer = reply
        _offer.value = entry.set.id
        try {
            reply.await()
        } finally {
            answer = null
            _offer.value = null
        }
    }

    fun decline() {
        _entries.value.firstOrNull { it.set.id == _offer.value }?.let {
            declined += keyOf(it)
            cancel(it.set.id)
        }
        answer?.complete(false)
    }

    private fun keyOf(entry: Entry) = "${entry.set.id}-${entry.set.version}"

    @Synchronized
    fun install(id: String) {
        val set = catalog.firstOrNull { it.id == id } ?: return
        if (jobs[id]?.isActive == true) return
        change(id) { it.copy(progress = 0f, error = null) }
        jobs[id] = scope.launch(Dispatchers.IO) {
            val zip = File(cache, "$id-${set.version}.zip")
            try {
                cache.mkdirs()
                download(set, zip) { bytes -> change(id) { it.copy(progress = if (set.bytes > 0) (bytes.toFloat() / set.bytes).coerceIn(0f, 1f) else 0f) } }
                unpack(set, zip)
                zip.delete()
                change(id) { it.copy(progress = null) }
                load()
                onChange()
                if (_offer.value == id) answer?.complete(true)
            } catch (e: CancellationException) {
                change(id) { it.copy(progress = null) }
                throw e
            } catch (e: Exception) {
                zip.delete()
                change(id) { it.copy(progress = null, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    private fun unpack(set: SkillSet, zip: File) {
        val fresh = File(folder, "${set.id}.new")
        val old = File(folder, "${set.id}.old")
        listOf(fresh, old).filter { it.exists() }.forEach { SafeDelete.tree(it, folder) }
        LogArchive.unpack(zip, fresh, setOf("md", "json"))
        if (read(fresh)?.let { it.set.id == set.id && it.set.version == set.version && it.complete } != true) {
            SafeDelete.tree(fresh, folder)
            throw IOException("The skill set is damaged")
        }
        val home = File(folder, set.id)
        if (home.exists() && !home.renameTo(old)) throw IOException(home.path)
        if (!fresh.renameTo(home)) {
            old.renameTo(home)
            throw IOException(home.path)
        }
        if (old.exists()) SafeDelete.tree(old, folder)
    }

    @Synchronized
    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    fun delete(id: String) {
        val home = File(folder, id)
        if (plainId.matches(id) && home.isDirectory) SafeDelete.tree(home, folder)
        load()
        onChange()
    }

    fun dismissError(id: String) = change(id) { it.copy(error = null) }

    private fun change(id: String, how: (Entry) -> Entry) = _entries.update { all -> all.map { if (it.set.id == id) how(it) else it } }

    companion object {
        const val FORMAT = 1
        const val CATALOG_URL = "https://github.com/maxjivi05/VibeCoder/releases/download/skill-sets/skill-sets.json"
        private const val CATALOG = "catalog.json"
        private const val ABOUT = "set.json"
        private const val SKILLS = "skills"
        private const val LOGS = "logs.json"
        private const val FRESH_MS = 6 * 60 * 60 * 1000L
        private const val RETRY_MS = 60_000L
        private const val CHECK_MS = 6_000L
        private val plainId = Regex("[a-z0-9-]{2,40}")
    }
}
