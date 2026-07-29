package com.coding.assistant.agent.tools

import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.concurrent.TimeUnit

class TermuxRepository(private val context: Context) {
    private val arch = "aarch64"
    private val repoBase = "https://packages.termux.dev/apt/termux-main"

    val prefix: File get() = File(context.filesDir, "usr")
    val binDir: File get() = File(prefix, "bin")
    val libDir: File get() = File(prefix, "lib")
    private val nativeLibDir: File get() = File(context.applicationInfo.nativeLibraryDir)
    private val homeDir: File get() = File(context.filesDir, "home")
    private val tmpDir: File get() = File(prefix, "tmp")
    private val stateFile: File get() = File(prefix, ".installed_pkgs")
    private val termuxPrefix = "data/data/com.termux/files/usr/"

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private var index: Map<String, PkgEntry>? = null
    private val installed: MutableSet<String> by lazy { loadState() }

    data class PkgEntry(
        val name: String,
        val version: String,
        val filename: String,
        val depends: List<String>,
    )

    fun isInstalled(name: String): Boolean = name in installed

    fun getInstalledPackages(): List<String> = installed.toList().sorted()

    fun getBinPaths(): List<String> = if (binDir.exists()) listOf(binDir.absolutePath) else emptyList()

    fun ownsPath(path: String): Boolean = File(path).absolutePath.startsWith(prefix.absolutePath)

    fun getExecEnv(): Map<String, String> {
        if (!prefix.exists()) return emptyMap()
        val p = prefix.absolutePath
        val caBundle = "$p/etc/tls/cert.pem"
        return mapOf(
            "PREFIX" to p,
            "HOME" to homeDir.absolutePath,
            "TMPDIR" to tmpDir.absolutePath,
            "LD_LIBRARY_PATH" to "$p/lib:/system/lib64:/system/lib",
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

    suspend fun install(name: String): String = withContext(Dispatchers.IO) {
        try {
            prepareDirs()
            val idx = loadIndex() ?: return@withContext "Failed to fetch Termux package index (no network?)"

            val out = StringBuilder()
            if (name != "termux-exec" && "termux-exec" !in installed && idx.containsKey("termux-exec")) {
                out.appendLine(installGraph("termux-exec", idx))
            }
            out.append(installGraph(name, idx))
            out.toString().trim()
        } catch (e: Exception) {
            "Failed to install $name: ${e.message}"
        }
    }

    suspend fun ensureRuntime(): String = withContext(Dispatchers.IO) {
        if ("termux-exec" in installed) return@withContext "runtime ready"
        prepareDirs()
        val idx = loadIndex() ?: return@withContext "no index"
        if (!idx.containsKey("termux-exec")) return@withContext "termux-exec not in repo"
        installGraph("termux-exec", idx)
    }

    private fun installGraph(name: String, idx: Map<String, PkgEntry>): String {
        val root = idx[name] ?: return buildString {
            appendLine("Package '$name' not found in Termux repository.")
            val near = idx.keys.filter { it.contains(name) }.take(8)
            if (near.isNotEmpty()) appendLine("Did you mean: ${near.joinToString(", ")}?")
        }.trim()

        val order = resolveDependencies(root, idx)
        val toInstall = order.filter { it.name !in installed }
        if (toInstall.isEmpty()) return "$name is already installed."

        val log = StringBuilder()
        for (entry in toInstall) log.appendLine(installOne(entry))
        markInstalled(toInstall.map { it.name })
        log.append("Installed $name and ${toInstall.size - 1} dependencies into ${prefix.absolutePath}.")
        return log.toString()
    }

    fun getLdPreload(): String? {
        val bundled = File(nativeLibDir, "libtermux-exec-ld-preload.so")
        if (bundled.exists()) return bundled.absolutePath
        val lib = File(libDir, "libtermux-exec-ld-preload.so")
        return if (lib.exists()) lib.absolutePath else null
    }

    fun getLauncher(): String? {
        val f = File(nativeLibDir, "libtermux-launcher.so")
        return if (f.exists()) f.absolutePath else null
    }

    fun remove(name: String): String {
        return if (installed.remove(name)) {
            persistState()
            "$name removed from package registry (files retained under prefix)."
        } else {
            "$name is not installed."
        }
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

    private fun loadIndex(): Map<String, PkgEntry>? {
        index?.let { return it }
        val url = "$repoBase/dists/stable/main/binary-$arch/Packages.gz"
        val text = try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                GZIPInputStream(resp.body!!.byteStream()).bufferedReader().readText()
            }
        } catch (_: Exception) {
            return null
        }
        val parsed = parseIndex(text)
        index = parsed
        return parsed
    }

    private fun parseIndex(text: String): Map<String, PkgEntry> {
        val result = HashMap<String, PkgEntry>()
        for (stanza in text.split("\n\n")) {
            if (stanza.isBlank()) continue
            var name: String? = null
            var version = ""
            var filename = ""
            val depends = mutableListOf<String>()
            var lastKey = ""
            for (line in stanza.lines()) {
                if (line.isEmpty()) continue
                if (line[0] == ' ' || line[0] == '\t') continue
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                lastKey = key
                when (key) {
                    "Package" -> name = value
                    "Version" -> version = value
                    "Filename" -> filename = value
                    "Depends" -> depends.addAll(parseDepends(value))
                }
            }
            val n = name ?: continue
            if (filename.isEmpty()) continue
            result[n] = PkgEntry(n, version, filename, depends)
        }
        return result
    }

    private fun parseDepends(value: String): List<String> =
        value.split(",").mapNotNull { dep ->
            val first = dep.split("|").first().trim()
            val nameOnly = first.substringBefore('(').trim()
            nameOnly.ifBlank { null }
        }

    private fun installOne(entry: PkgEntry): String {
        val url = "$repoBase/${entry.filename}"
        val deb = File(tmpDir, entry.name.replace('/', '_') + ".deb")
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return "  ${entry.name}: download failed (HTTP ${resp.code})"
            deb.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
        }
        try {
            val dataEntry = extractDataStream(deb) ?: return "  ${entry.name}: no data.tar in package"
            dataEntry.use { untarIntoPrefix(it) }
        } finally {
            deb.delete()
        }
        return "  ${entry.name} ${entry.version} ✓"
    }

    private fun extractDataStream(deb: File): InputStream? {
        val raw = BufferedInputStream(deb.inputStream())
        val magic = ByteArray(8)
        if (raw.read(magic) != 8 || String(magic) != "!<arch>\n") { raw.close(); return null }
        while (true) {
            val header = ByteArray(60)
            var read = 0
            while (read < 60) {
                val r = raw.read(header, read, 60 - read)
                if (r == -1) { raw.close(); return null }
                read += r
            }
            val fname = String(header, 0, 16).trim().trimEnd('/')
            val size = String(header, 48, 10).trim().toLongOrNull() ?: run { raw.close(); return null }
            if (fname.startsWith("data.tar")) {
                val limited = LimitedInputStream(raw, size)
                return when {
                    fname.endsWith(".xz") -> XZInputStream(limited)
                    fname.endsWith(".gz") -> GZIPInputStream(limited)
                    fname.endsWith(".zst") -> {
                        raw.close()
                        throw UnsupportedOperationException(
                            "zstd-compressed package not supported (termux-main ships .xz)"
                        )
                    }
                    else -> limited
                }
            }
            var toSkip = size + (size and 1L)
            while (toSkip > 0) {
                val s = raw.skip(toSkip)
                if (s <= 0) break
                toSkip -= s
            }
        }
    }

    private fun untarIntoPrefix(tar: InputStream) {
        val block = ByteArray(512)
        var pendingLongName: String? = null
        while (true) {
            if (!readFully(tar, block)) break
            if (block.all { it == 0.toByte() }) break

            val rawName = cString(block, 0, 100)
            val prefixField = cString(block, 345, 155)
            var name = if (prefixField.isNotEmpty()) "$prefixField/$rawName" else rawName
            pendingLongName?.let { name = it; pendingLongName = null }

            val size = octal(block, 124, 12)
            val mode = octal(block, 100, 8)
            val type = block[156].toInt().toChar()
            val linkName = cString(block, 157, 100)
            val dataLen = size
            val padded = ((dataLen + 511) / 512) * 512

            when (type) {
                'L' -> {
                    val nameBytes = readBlocks(tar, dataLen, padded)
                    pendingLongName = String(nameBytes).trimEnd(' ')
                    continue
                }
                '5' -> {
                    mappedFile(name)?.mkdirs()
                    skip(tar, padded)
                }
                '2' -> {
                    val target = mappedFile(name)
                    if (target != null) {
                        target.parentFile?.mkdirs()
                        if (target.exists()) target.delete()
                        try { Os.symlink(linkName, target.absolutePath) } catch (_: Throwable) {}
                    }
                    skip(tar, padded)
                }
                '0', ' ', '7' -> {
                    val target = mappedFile(name)
                    if (target == null) { skip(tar, padded); }
                    else {
                        target.parentFile?.mkdirs()
                        val data = readBlocks(tar, dataLen, padded)
                        target.writeBytes(data)
                        if (mode and 0b001_001_001L != 0L) target.setExecutable(true, false)
                        target.setReadable(true, false)
                    }
                }
                else -> skip(tar, padded)
            }
        }
        rewriteShebangs()
    }

    private fun mappedFile(name: String): File? {
        val idx = name.indexOf(termuxPrefix)
        if (idx == -1) return null
        val rel = name.substring(idx + termuxPrefix.length).trimStart('/')
        if (rel.isEmpty()) return null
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
                val text = f.readText()
                if (theirs in text) f.writeText(text.replace(theirs, ours))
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

    private fun octal(buf: ByteArray, off: Int, len: Int): Long {
        val s = cString(buf, off, len).trim().trim(' ', ' ')
        if (s.isEmpty()) return 0
        return s.toLongOrNull(8) ?: 0
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val r = input.read(buf, read, buf.size - read)
            if (r == -1) return read != 0 && read == buf.size
            read += r
        }
        return true
    }

    private fun readBlocks(input: InputStream, dataLen: Long, padded: Long): ByteArray {
        val data = ByteArray(dataLen.toInt())
        var read = 0
        while (read < data.size) {
            val r = input.read(data, read, data.size - read)
            if (r == -1) break
            read += r
        }
        skip(input, padded - dataLen)
        return data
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

    private fun markInstalled(names: List<String>) {
        if (installed.addAll(names)) persistState()
    }

    private fun persistState() {
        try { prefix.mkdirs(); stateFile.writeText(installed.joinToString("\n")) } catch (_: Exception) {}
    }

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
}
