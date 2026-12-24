package com.coding.assistant.agent.tools

import android.content.Context
import android.system.Os
import com.coding.assistant.net.read
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.concurrent.TimeUnit

class TermuxRepository(private val context: Context) {
    private val arch = "aarch64"
    private val repoBase = "https://packages.termux.dev/apt/termux-main"

    val prefix: File get() = File(context.filesDir, "usr")
    val binDir: File get() = File(prefix, "bin")
    val libDir: File get() = File(prefix, "lib")
    private val homeDir: File get() = File(context.filesDir, "home")
    private val tmpDir: File get() = File(prefix, "tmp")
    private val indexFile: File get() = File(context.cacheDir, "termux-packages.gz")
    private val manifestDir: File get() = File(prefix, "var/lib/vibecoder")
    private val stateFile: File get() = File(prefix, ".installed_pkgs")
    private val termuxPrefix = "data/data/com.termux/files/usr/"

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var index: Map<String, PkgEntry>? = null
    private val installed: MutableSet<String> by lazy { loadState() }

    data class PkgEntry(
        val name: String,
        val version: String,
        val filename: String,
        val depends: List<String>,
        val sha256: String,
    )

    data class InstallResult(val ok: Boolean, val message: String)

    private val installMutex = Mutex()

    fun isInstalled(name: String): Boolean = name in installed

    fun getInstalledPackages(): List<String> = installed.toList().sorted()

    fun getBinPaths(): List<String> = if (binDir.exists()) listOf(binDir.absolutePath) else emptyList()

    fun getExecEnv(): Map<String, String> {
        if (!prefix.exists()) return emptyMap()
        val p = prefix.absolutePath
        val caBundle = "$p/etc/tls/cert.pem"
        return mapOf(
            "PREFIX" to p,
            "HOME" to homeDir.apply { mkdirs() }.absolutePath,
            "TMPDIR" to tmpDir.absolutePath,
            "LD_LIBRARY_PATH" to "${SystemLibs.linkInto(libDir, File(prefix, "syslib"), File(SYSTEM_LIBS))}:$p/lib:$SYSTEM_LIBS:/system/lib",
            "LANG" to "en_US.UTF-8",
            "GIT_EXEC_PATH" to "$p/libexec/git-core",
            "GIT_TEMPLATE_DIR" to "$p/share/git-core/templates",
            "SSL_CERT_FILE" to caBundle,
            "SSL_CERT_DIR" to "$p/etc/tls/certs",
            "GIT_SSL_CAINFO" to caBundle,
            "CURL_CA_BUNDLE" to caBundle,
            "TERMUX__PREFIX" to p,
        )
    }

    suspend fun install(name: String): InstallResult = withContext(Dispatchers.IO) {
        installMutex.withLock {
            try {
                prepareDirs()
                val idx = loadIndex()
                    ?: return@withLock InstallResult(false, "Could not fetch the Termux package index (no network?)")
                try {
                    installGraph(name, idx)
                } catch (e: StalePackage) {
                    index = null
                    installGraph(name, loadIndex(maxAgeMs = 0) ?: throw e)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                InstallResult(false, "Failed to install $name: ${e.message}")
            }
        }
    }

    suspend fun refreshIndex(): Boolean = withContext(Dispatchers.IO) {
        installMutex.withLock {
            index = null
            loadIndex(maxAgeMs = 0) != null
        }
    }

    suspend fun upgrade(): InstallResult = withContext(Dispatchers.IO) {
        installMutex.withLock {
            index = null
            val idx = loadIndex(maxAgeMs = 0) ?: return@withLock InstallResult(false, "Could not fetch the package index")
            try {
                val outdated = installed.mapNotNull { idx[it] }.filter { versionOf(it.name) != it.version }
                fetchAll(outdated)
                InstallResult(true, if (outdated.isEmpty()) "Everything is up to date" else "Updated ${outdated.joinToString { it.name }}")
            } catch (e: IOException) {
                InstallResult(false, "Upgrade failed: ${e.message}")
            }
        }
    }

    private fun versionFile(name: String) = File(manifestDir, "$name.version")

    private fun versionOf(name: String): String? = versionFile(name).takeIf { it.isFile }?.readText()

    private suspend fun fetchAll(entries: List<PkgEntry>) {
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            installOne(entry)
            installed.add(entry.name)
            persistState()
        }
        rewriteShebangs()
    }

    private suspend fun installGraph(name: String, idx: Map<String, PkgEntry>): InstallResult {
        val root = idx[name] ?: run {
            val near = idx.keys.filter { it.contains(name) }.sorted().take(8)
            val hint = if (near.isEmpty()) "" else " Did you mean: ${near.joinToString(", ")}?"
            return InstallResult(false, "Package '$name' was not found.$hint")
        }
        val pending = resolveDependencies(root, idx)
            .filter { entry -> entry.name !in installed || versionOf(entry.name).let { it != null && it != entry.version } }
        if (pending.isEmpty()) return InstallResult(true, "$name is already installed.")

        fetchAll(pending)
        val extra = if (pending.size > 1) " with ${pending.size - 1} dependencies" else ""
        return InstallResult(true, "Installed $name ${root.version}$extra.")
    }

    fun remove(name: String): String {
        if (!installed.remove(name)) return "$name is not installed."
        persistState()
        val manifest = File(manifestDir, "$name.list")
        val kept = installed.flatMap { other ->
            runCatching { File(manifestDir, "$other.list").readLines() }.getOrDefault(emptyList())
        }.toSet()
        runCatching { manifest.readLines() }.getOrDefault(emptyList())
            .filter { it !in kept }
            .forEach { File(prefix, it).delete() }
        manifest.delete()
        versionFile(name).delete()
        return "Removed $name."
    }

    suspend fun search(query: String): List<String> = withContext(Dispatchers.IO) {
        val idx = loadIndex() ?: return@withContext emptyList()
        idx.keys.filter { it.contains(query, ignoreCase = true) }.sorted()
    }

    private fun resolveDependencies(root: PkgEntry, idx: Map<String, PkgEntry>): List<PkgEntry> {
        val ordered = LinkedHashMap<String, PkgEntry>()
        val visiting = HashSet<String>()

        fun visit(entry: PkgEntry) {
            if (entry.name in ordered || entry.name in visiting) return
            visiting.add(entry.name)
            for (dep in entry.depends) {
                val depEntry = idx[dep] ?: continue
                visit(depEntry)
            }
            visiting.remove(entry.name)
            ordered[entry.name] = entry
        }
        visit(root)
        return ordered.values.toList()
    }

    private suspend fun loadIndex(maxAgeMs: Long = INDEX_MAX_AGE_MS): Map<String, PkgEntry>? {
        index?.let { return it }
        val fresh = indexFile.exists() && System.currentTimeMillis() - indexFile.lastModified() < maxAgeMs
        if (!fresh && !downloadIndex() && !indexFile.exists()) return null
        return try {
            GZIPInputStream(indexFile.inputStream()).bufferedReader().use { parseIndex(it.readText()) }
                .also { index = it }
        } catch (_: Exception) {
            indexFile.delete()
            null
        }
    }

    private suspend fun downloadIndex(): Boolean = try {
        val url = "$repoBase/dists/stable/main/binary-$arch/Packages.gz"
        val part = File(indexFile.path + ".part")
        http.newCall(Request.Builder().url(url).build()).read { resp ->
            resp.isSuccessful && run {
                part.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
                part.renameTo(indexFile)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private fun parseIndex(text: String): Map<String, PkgEntry> {
        val result = HashMap<String, PkgEntry>()
        for (stanza in text.split("\n\n")) {
            if (stanza.isBlank()) continue
            var name: String? = null
            var version = ""
            var filename = ""
            val depends = mutableListOf<String>()
            var sha256 = ""
            for (line in stanza.lines()) {
                if (line.isEmpty()) continue
                if (line[0] == ' ' || line[0] == '\t') continue
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                when (key) {
                    "Package" -> name = value
                    "Version" -> version = value
                    "Filename" -> filename = value
                    "SHA256" -> sha256 = value
                    "Depends" -> depends.addAll(parseDepends(value))
                }
            }
            val n = name ?: continue
            if (filename.isEmpty()) continue
            result[n] = PkgEntry(n, version, filename, depends, sha256)
        }
        return result
    }

    private fun parseDepends(value: String): List<String> =
        value.split(",").mapNotNull { dep ->
            val first = dep.split("|").first().trim()
            val nameOnly = first.substringBefore('(').trim()
            nameOnly.ifBlank { null }
        }

    private suspend fun installOne(entry: PkgEntry) {
        val deb = File(tmpDir, entry.name.replace('/', '_') + ".deb")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url("$repoBase/${entry.filename}").build()).read { resp ->
                if (resp.code == 404) throw StalePackage("${entry.name}: this version is no longer offered")
                if (!resp.isSuccessful) throw IOException("${entry.name}: download failed (HTTP ${resp.code})")
                DigestInputStream(resp.body!!.byteStream(), digest).use { input ->
                    deb.outputStream().use { out -> input.copyTo(out) }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(entry.sha256, ignoreCase = true)) {
                throw IOException("${entry.name}: checksum mismatch, the download was rejected")
            }
            BufferedInputStream(deb.inputStream()).use { raw ->
                val data = extractDataStream(raw) ?: throw IOException("${entry.name}: no data archive in the package")
                val files = untarIntoPrefix(data)
                manifestDir.mkdirs()
                File(manifestDir, "${entry.name}.list").writeText(files.joinToString("\n"))
                versionFile(entry.name).writeText(entry.version)
            }
        } finally {
            deb.delete()
        }
    }

    private fun extractDataStream(raw: InputStream): InputStream? {
        val magic = ByteArray(8)
        if (!readFully(raw, magic) || String(magic) != "!<arch>\n") return null
        val header = ByteArray(60)
        while (readFully(raw, header)) {
            val name = String(header, 0, 16).trim().trimEnd('/')
            val size = String(header, 48, 10).trim().toLongOrNull() ?: return null
            if (!name.startsWith("data.tar")) {
                skip(raw, size + (size and 1L))
                continue
            }
            val limited = LimitedInputStream(raw, size)
            return when {
                name.endsWith(".xz") -> XZInputStream(limited)
                name.endsWith(".gz") -> GZIPInputStream(limited)
                name == "data.tar" -> limited
                else -> throw IOException("unsupported package compression: $name")
            }
        }
        return null
    }

    private fun untarIntoPrefix(tar: InputStream): List<String> {
        val written = ArrayList<String>()
        val block = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        while (readFully(tar, block)) {
            if (block.all { it == 0.toByte() }) break
            val shortName = cString(block, 0, 100)
            val namePrefix = cString(block, 345, 155)
            val size = octal(block, 124, 12)
            val mode = octal(block, 100, 8)
            val type = block[156].toInt().toChar()
            val padding = (512 - size % 512) % 512

            if (type == 'L' || type == 'K') {
                val text = String(readExactly(tar, size.toInt())).trimEnd('\u0000')
                skip(tar, padding)
                if (type == 'L') longName = text else longLink = text
                continue
            }
            val name = longName ?: if (namePrefix.isNotEmpty()) "$namePrefix/$shortName" else shortName
            val link = longLink ?: cString(block, 157, 100)
            longName = null
            longLink = null

            val target = mappedFile(name)
            val regular = type == '0' || type == '\u0000' || type == '7'
            if (target == null || !(regular || type in "125")) {
                skip(tar, size + padding)
                continue
            }
            if (type == '5') {
                target.mkdirs()
                skip(tar, size + padding)
                continue
            }
            target.parentFile?.mkdirs()
            target.delete()
            when {
                regular -> {
                    target.outputStream().use { copyExactly(tar, it, size) }
                    skip(tar, padding)
                    if (mode and 0b001_001_001L != 0L) target.setExecutable(true, false)
                    target.setReadable(true, false)
                }
                type == '2' -> Os.symlink(localPath(link), target.absolutePath)
                else -> mappedFile(link)?.copyTo(target, overwrite = true)?.setExecutable(true, false)
            }
            written += target.relativeTo(prefix).path
        }
        return written
    }

    private fun localPath(link: String): String =
        if (link.startsWith("/$termuxPrefix")) File(prefix, link.removePrefix("/$termuxPrefix")).path else link

    private fun mappedFile(name: String): File? {
        val idx = name.indexOf(termuxPrefix)
        if (idx == -1) return null
        val rel = name.substring(idx + termuxPrefix.length).trimStart('/')
        if (rel.isEmpty() || rel.split('/').any { it == ".." }) return null
        return File(prefix, rel)
    }

    private fun rewriteShebangs() {
        val bin = binDir.listFiles() ?: return
        val ours = prefix.absolutePath
        val theirs = "/data/data/com.termux/files/usr"
        for (f in bin) {
            if (!f.isFile || f.length() < 2) continue
            try {
                val head = ByteArray(2)
                f.inputStream().use { it.read(head) }
                if (head[0] != '#'.code.toByte() || head[1] != '!'.code.toByte()) continue
                val text = f.readText(Charsets.ISO_8859_1)
                val fixed = text.replace(theirs, ours).replaceFirst(Regex("^#!\\s*/usr/bin/env"), "#!/system/bin/env")
                if (fixed != text) f.writeText(fixed, Charsets.ISO_8859_1)
            } catch (_: Exception) {  }
        }
    }

    private fun prepareDirs() {
        listOf(prefix, binDir, libDir, homeDir, tmpDir, File(prefix, "etc"), File(prefix, "share"))
            .forEach { it.mkdirs() }
    }

    private fun cString(buf: ByteArray, off: Int, len: Int): String {
        var end = off
        val max = off + len
        while (end < max && buf[end] != 0.toByte()) end++
        return String(buf, off, end - off)
    }

    private fun octal(buf: ByteArray, off: Int, len: Int): Long =
        cString(buf, off, len).trim().toLongOrNull(8) ?: 0

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val r = input.read(buf, read, buf.size - read)
            if (r == -1) return false
            read += r
        }
        return true
    }

    private fun readExactly(input: InputStream, size: Int): ByteArray {
        val data = ByteArray(size)
        if (!readFully(input, data)) throw IOException("truncated package")
        return data
    }

    private fun copyExactly(input: InputStream, output: OutputStream, size: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) throw IOException("truncated package")
            output.write(buffer, 0, n)
            remaining -= n
        }
    }

    private fun skip(input: InputStream, n: Long) {
        var remaining = n
        val junk = ByteArray(8192)
        while (remaining > 0) {
            val s = input.skip(remaining)
            if (s > 0) { remaining -= s; continue }
            val r = input.read(junk, 0, minOf(junk.size.toLong(), remaining).toInt())
            if (r == -1) break
            remaining -= r
        }
    }

    private fun loadState(): MutableSet<String> = try {
        if (stateFile.exists()) stateFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        else mutableSetOf()
    } catch (_: Exception) { mutableSetOf() }

    private fun persistState() {
        try { prefix.mkdirs(); stateFile.writeText(installed.joinToString("\n")) } catch (_: Exception) {}
    }

    private class StalePackage(message: String) : IOException(message)

    private class LimitedInputStream(private val src: InputStream, private var limit: Long) : InputStream() {
        override fun read(): Int {
            if (limit <= 0) return -1
            val b = src.read()
            if (b != -1) limit--
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (limit <= 0) return -1
            val r = src.read(b, off, minOf(len.toLong(), limit).toInt())
            if (r > 0) limit -= r
            return r
        }
        override fun close() {}
    }

    private companion object {
        const val INDEX_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val SYSTEM_LIBS = "/system/lib64"
    }
}
