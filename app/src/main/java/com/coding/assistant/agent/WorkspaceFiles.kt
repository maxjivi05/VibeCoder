package com.coding.assistant.agent

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.coding.assistant.workspace.FileEntry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class WorkspaceFiles(
    private val context: Context?,
    private val rootUri: Uri?,
    private val root: String,
    private val sandbox: File? = null,
    private val readOnly: File? = null,
) {
    data class ReadResult(val text: String, val truncated: Boolean, val totalBytes: Long)

    private sealed interface Target {
        data class Direct(val file: File) : Target
        data class Document(val relative: List<String>) : Target
    }

    val rootDir: File? get() = root.takeIf { it.startsWith("/") }?.let(::File)

    private fun locate(path: String): Target {
        val clean = path.trim().removePrefix("file://")
        if (rootUri != null && !clean.startsWith("/")) {
            val whole = segments(clean)
            val prefixed = root.isNotEmpty() && clean.startsWith("$root/") && ".." !in whole && find(whole) == null
            val relative = if (prefixed) segments(clean.removePrefix("$root/")) else whole
            if (relative.isEmpty() || ".." in relative) throw IOException("Invalid path: $path")
            return Target.Document(relative)
        }
        val file = if (clean.startsWith("/")) File(clean) else File(root, clean)
        if (sandbox != null && !isReadOnly(file) && !file.canonicalFile.startsWith(sandbox.canonicalFile)) {
            throw IOException("Sandbox mode is on: $path is outside ${sandbox.path}")
        }
        return Target.Direct(file)
    }

    private fun isReadOnly(file: File): Boolean = readOnly != null && file.canonicalFile.startsWith(readOnly.canonicalFile)

    private fun segments(path: String): List<String> = path.split('/').filter { it.isNotEmpty() && it != "." }

    fun fileFor(path: String): File? = (runCatching { locate(path) }.getOrNull() as? Target.Direct)?.file

    fun isDocumentPath(path: String): Boolean = runCatching { locate(path) }.getOrNull() is Target.Document

    fun exists(path: String): Boolean = when (val t = locate(path)) {
        is Target.Direct -> t.file.exists()
        is Target.Document -> find(t.relative) != null
    }

    fun isFile(path: String): Boolean = when (val t = locate(path)) {
        is Target.Direct -> t.file.isFile
        is Target.Document -> find(t.relative)?.isFile == true
    }

    fun readBytes(path: String, limit: Int): Pair<ByteArray, Long> = when (val t = locate(path)) {
        is Target.Direct -> {
            if (!t.file.exists()) throw FileNotFoundException("File not found: $path${similar(t.file)}")
            if (!t.file.isFile) throw IOException("$path is a folder. It contains: ${listing(t.file)}")
            t.file.inputStream().use { it.readUpTo(limit) } to t.file.length()
        }
        is Target.Document -> {
            val doc = find(t.relative) ?: throw FileNotFoundException("File not found: $path")
            val bytes = resolver().openInputStream(doc.uri)?.use { it.readUpTo(limit) }
                ?: throw IOException("Cannot open $path")
            bytes to doc.length()
        }
    }

    fun readTextLimited(path: String, maxBytes: Int): Result<ReadResult> = runCatching {
        val (bytes, total) = readBytes(path, maxBytes.coerceAtLeast(1))
        if (bytes.take(BINARY_PROBE).any { it == 0.toByte() }) throw IOException("$path is a binary file ($total bytes)")
        val truncated = total > bytes.size
        val text = String(bytes, Charsets.UTF_8)
        ReadResult(if (truncated) text.trimEnd('�') else text, truncated, total)
    }

    fun list(path: String): Result<List<FileEntry>> = runCatching {
        fun child(name: String) = if (path.isEmpty()) name else "${path.trimEnd('/')}/$name"
        val target = if (isRoot(path)) null else locate(path)
        val entries = if (rootUri != null && target !is Target.Direct) {
            val folder = if (target is Target.Document) find(target.relative) else tree()
            folder?.listFiles().orEmpty().mapNotNull { doc ->
                doc.name?.let { FileEntry(it, child(it), doc.isDirectory, doc.length()) }
            }
        } else {
            val folder = (target as? Target.Direct)?.file ?: rootDir
            folder?.listFiles().orEmpty().map { FileEntry(it.name, child(it.name), it.isDirectory, it.length()) }
        }
        entries.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    fun isRoot(path: String): Boolean = path.trimEnd('/').let { it.isEmpty() || it == root.trimEnd('/') }

    fun documentUri(path: String): Uri? = (locate(path) as? Target.Document)?.let { find(it.relative)?.uri }

    private fun listing(dir: File): String = dir.listFiles().orEmpty()
        .sortedWith(compareBy({ !it.isDirectory }, { it.name }))
        .let { files ->
            files.take(MAX_LISTED).joinToString(", ") { if (it.isDirectory) "${it.name}/" else it.name } +
                if (files.size > MAX_LISTED) ", ... ${files.size - MAX_LISTED} more" else ""
        }.ifEmpty { "nothing" }

    private fun similar(missing: File): String {
        val base = rootDir?.takeIf { it.isDirectory } ?: return ""
        val matches = base.walkTopDown()
            .onEnter { it == base || (it.name !in SKIPPED_DIRS && !it.name.startsWith(".") && !Files.isSymbolicLink(it.toPath())) }
            .take(MAX_SEARCHED)
            .filter { it.isFile && it.name.equals(missing.name, ignoreCase = true) }
            .take(MAX_SIMILAR)
            .map { it.relativeTo(base).path }
            .toList()
        return if (matches.isEmpty()) "" else ". Did you mean ${matches.joinToString(" or ")}?"
    }

    fun readAll(path: String): Result<ByteArray> = runCatching {
        val (bytes, total) = readBytes(path, MAX_EDITABLE_BYTES)
        if (total > bytes.size) throw IOException("$path is too large to edit ($total bytes)")
        bytes
    }

    fun readText(path: String): Result<String> = readAll(path).mapCatching { bytes ->
        if (bytes.take(BINARY_PROBE).any { it == 0.toByte() }) throw IOException("$path is a binary file (${bytes.size} bytes)")
        try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw IOException("$path is not UTF-8 text, so editing it would damage it")
        }
    }

    fun writeText(path: String, content: String): Result<Unit> = writeAll(path, content.toByteArray())

    fun writeAll(path: String, content: ByteArray): Result<Unit> = runCatching {
        when (val t = locate(path)) {
            is Target.Direct -> {
                if (isReadOnly(t.file)) throw IOException("$path is read-only")
                writeAtomically(t.file, content)
            }
            is Target.Document -> {
                val doc = find(t.relative) ?: create(t.relative)
                resolver().openOutputStream(doc.uri, "wt")?.use { it.write(content) }
                    ?: throw IOException("Cannot write $path")
            }
        }
    }

    fun delete(path: String): Boolean = when (val t = locate(path)) {
        is Target.Direct -> !isReadOnly(t.file) && t.file.isFile && t.file.delete()
        is Target.Document -> find(t.relative)?.takeIf { it.isFile }?.delete() == true
    }

    private fun writeAtomically(requested: File, content: ByteArray) {
        val file = if (requested.exists()) requested.canonicalFile else requested
        if (file.isDirectory) throw IOException("${file.path} is a directory")
        val parent = file.absoluteFile.parentFile ?: throw IOException("Invalid path: ${file.path}")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create ${parent.path}")
        val temp = File(parent, ".${file.name}.${System.nanoTime()}.tmp")
        try {
            temp.writeBytes(content)
            if (file.exists() && file.canExecute()) temp.setExecutable(true, false)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun resolver() = (context ?: throw IOException("No context")).contentResolver

    private fun tree(): DocumentFile =
        DocumentFile.fromTreeUri(context ?: throw IOException("No context"), rootUri ?: throw IOException("No folder"))
            ?: throw IOException("Cannot open the workspace folder")

    private fun find(relative: List<String>): DocumentFile? =
        relative.fold(tree() as DocumentFile?) { dir, name -> dir?.findFile(name) }

    private fun create(relative: List<String>): DocumentFile {
        var dir = tree()
        for (name in relative.dropLast(1)) {
            dir = dir.findFile(name) ?: dir.createDirectory(name) ?: throw IOException("Cannot create $name")
        }
        return dir.createFile("application/octet-stream", relative.last())
            ?: throw IOException("Cannot create ${relative.last()}")
    }

    private fun InputStream.readUpTo(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n == -1) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_EDITABLE_BYTES = 4 * 1024 * 1024
        private const val BINARY_PROBE = 4096
        private const val MAX_LISTED = 60
        private const val MAX_SIMILAR = 4
        private const val MAX_SEARCHED = 5_000
        private val SKIPPED_DIRS = setOf("node_modules", "build", "target", "dist", "__pycache__", "venv")
    }
}
