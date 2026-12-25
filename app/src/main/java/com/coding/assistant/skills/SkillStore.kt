package com.coding.assistant.skills

import android.content.Context
import com.coding.assistant.SafeDelete
import com.coding.assistant.net.Web
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val body: String,
    val builtIn: Boolean = false,
    val enabled: Boolean = true,
    val set: String? = null,
) {
    fun toFile(): String = "---\nname: $name\ndescription: $description\n---\n$body\n"

    companion object {
        const val MAX_BODY = 16_000
        private val head = Regex("""\A\uFEFF?\s*---\s*\n(.*?)\n---\s*\n?""", RegexOption.DOT_MATCHES_ALL)

        fun idOf(name: String): String = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(48)

        fun parse(id: String, text: String, fallback: String = id): Skill? {
            val clean = text.replace("\r\n", "\n")
            val match = head.find(clean)
            val fields = match?.groupValues?.get(1).orEmpty().let(::fields)
            val body = clean.substring(match?.range?.last?.plus(1) ?: 0).trim().take(MAX_BODY)
            val title = Regex("""(?m)^#\s+(.+)$""").find(body)?.groupValues?.get(1)
            val name = fields["name"] ?: title ?: fallback
            if (body.isEmpty() || name.isBlank()) return null
            val about = fields["description"] ?: body.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("#") }.orEmpty()
            return Skill(id.ifBlank { idOf(name) }, name.trim(), about.trim().take(400), body)
        }

        private fun fields(text: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            var key: String? = null
            for (line in text.lines()) {
                val start = Regex("""^([\w-]+):\s*(.*)$""").find(line)
                if (start != null) {
                    key = start.groupValues[1].lowercase()
                    out[key] = start.groupValues[2].trim().takeUnless { it in listOf(">", "|", ">-", "|-") }.orEmpty().trim('"', '\'')
                } else if (key != null && line.startsWith(" ")) {
                    out[key] = "${out[key].orEmpty()} ${line.trim()}".trim()
                }
            }
            return out.filterValues { it.isNotBlank() }
        }
    }
}

class SkillStore(private val context: Context, private val web: Web, private val sets: SkillSets) {
    private val folder = File(context.filesDir, "skills")
    private val prefs = context.getSharedPreferences("skills", Context.MODE_PRIVATE)
    private val _skills = MutableStateFlow(load())
    val skills: StateFlow<List<Skill>> = _skills
    val enabled: List<Skill> get() = _skills.value.filter { it.enabled }

    init {
        sets.onChange = { _skills.value = load() }
    }

    private fun originals(): List<Skill> = sets.skills + context.assets.list(ASSETS).orEmpty().mapNotNull { name ->
        Skill.parse(name.removeSuffix(".md"), context.assets.open("$ASSETS/$name").bufferedReader().readText())?.copy(builtIn = true)
    }

    private fun load(): List<Skill> {
        val off = prefs.getStringSet(OFF, emptySet()).orEmpty()
        val own = folder.listFiles().orEmpty().mapNotNull { dir ->
            File(dir, FILE).takeIf { it.isFile }?.let { file -> runCatching { Skill.parse(dir.name, file.readText()) }.getOrNull() }
        }
        val ids = own.map { it.id }.toSet()
        val shipped = originals().filterNot { it.id in ids }
        return (own.sortedBy { it.name.lowercase() } + shipped.sortedBy { it.name.lowercase() }).map { it.copy(enabled = it.id !in off) }
    }

    fun setEnabled(id: String, on: Boolean) {
        val off = prefs.getStringSet(OFF, emptySet()).orEmpty()
        prefs.edit().putStringSet(OFF, if (on) off - id else off + id).apply()
        _skills.value = load()
    }

    fun save(id: String?, name: String, description: String, body: String): Result<Skill> = runCatching {
        val key = id ?: unused(Skill.idOf(name).ifEmpty { "skill" })
        val skill = Skill(key, name.trim().replace('\n', ' '), description.trim().replace('\n', ' '), body.trim().take(Skill.MAX_BODY))
        val dir = File(folder, key)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException(dir.path)
        File(dir, FILE).writeText(skill.toFile())
        _skills.value = load()
        skill
    }

    fun import(text: String, source: String): Result<Skill> {
        val file = source.substringBefore('?').trimEnd('/').split('/')
        val stem = file.last().substringBeforeLast('.')
        val skill = Skill.parse("", text, if (stem.equals("skill", true)) file.dropLast(1).lastOrNull().orEmpty() else stem)
            ?: return Result.failure(IOException("empty"))
        val taken = _skills.value.map { it.name.lowercase() }.toSet()
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) skill.name else "${skill.name} $it" }.first { it.lowercase() !in taken }
        return save(null, name, skill.description, skill.body)
    }

    suspend fun importFrom(url: String): Result<Skill> = runCatching {
        val page = web.fetch(rawUrl(url.trim()), accept = "text/plain,*/*;q=0.5", maxBytes = MAX_DOWNLOAD)
        if (page.code !in 200..299) throw IOException("HTTP ${page.code}")
        if (page.type.contains("html")) throw IOException("this is a web page, not a skill file")
        import(page.body, rawUrl(url.trim())).getOrThrow()
    }

    fun delete(id: String) {
        val dir = File(folder, id)
        if (dir.isDirectory) SafeDelete.tree(dir, folder)
        if (originals().none { it.id == id }) setEnabled(id, true) else _skills.value = load()
    }

    fun isChanged(skill: Skill): Boolean = !skill.builtIn && originals().any { it.id == skill.id }

    private fun unused(id: String): String {
        val taken = _skills.value.map { it.id }.toSet()
        return generateSequence(1) { it + 1 }.map { if (it == 1) id else "$id-$it" }.first { it !in taken }
    }

    companion object {
        private const val ASSETS = "skills"
        private const val FILE = "SKILL.md"
        private const val OFF = "off"
        private const val MAX_DOWNLOAD = 200_000

        fun rawUrl(url: String): String {
            val match = Regex("""^https://github\.com/([^/]+/[^/]+)/(blob|tree)/([^?#]+?)/?(?:[?#].*)?$""").find(url) ?: return url
            val (repo, kind, path) = match.destructured
            return "https://raw.githubusercontent.com/$repo/$path" + if (kind == "tree") "/$FILE" else ""
        }
    }
}
