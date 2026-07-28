package com.coding.assistant.agent

import android.content.Context
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * Helper for file I/O that falls back to SAF (Storage Access Framework)
 * when direct filesystem access fails (e.g., EROFS on external SD cards).
 * SAF writes use the tree URI the user granted via OpenDocumentTree.
 */
class SafeFileHelper(
    private val context: Context?,
    private val workspaceRootUri: Uri?,
    private val workspaceRootName: String?,
) {

    /**
     * Resolve a model-supplied path to an absolute one. A relative path (e.g. "src/main.py")
     * is resolved INSIDE the active project root, so the model works in the picked repo
     * without needing to know its absolute location. Absolute paths pass through unchanged.
     */
    private fun resolve(filePath: String): String {
        if (filePath.startsWith("/")) return filePath
        val root = workspaceRootName
        if (!root.isNullOrBlank() && root.startsWith("/")) return File(root, filePath).path
        // No workspace selected: resolve into the app's default working dir (which the
        // shell's cwd also points at) instead of "/", which is read-only. This is what
        // lets the model create + run a script (e.g. write script.py, then `python
        // script.py`) even with no repo open.
        context?.filesDir?.let { fd ->
            val base = File(fd, "projects").apply { mkdirs() }
            return File(base, filePath).path
        }
        return filePath
    }

    fun readText(filePath: String): Result<String> {
        val path = resolve(filePath)
        val direct = tryDirectRead(path)
        if (direct.isSuccess) return direct
        if (context != null && workspaceRootUri != null) {
            val saf = trySafRead(path)
            if (saf.isSuccess) return saf
        }
        return direct
    }

    /** Result of a bounded read: text (≤ maxBytes), whether more remained, and total size. */
    data class ReadResult(val text: String, val truncated: Boolean, val totalBytes: Long)

    /** Byte size of a file, or -1 if unknown. */
    fun size(filePath: String): Long {
        val path = resolve(filePath)
        val f = File(path)
        if (f.exists()) return f.length()
        if (context != null && workspaceRootUri != null) {
            val saf = resolveSafFile(path)
            if (saf != null && saf.exists()) return saf.length()
        }
        return -1
    }

    /**
     * Read at most [maxBytes] bytes of a file as UTF-8 — never loads the whole file into
     * memory, so a huge/binary file can't OOM the process.
     */
    fun readTextLimited(filePath: String, maxBytes: Int): Result<ReadResult> {
        val cap = maxBytes.coerceAtLeast(1)
        val path = resolve(filePath)
        val direct = runCatching {
            val file = File(path)
            if (!file.exists()) throw java.io.FileNotFoundException(path)
            val total = file.length()
            val bytes = file.inputStream().use { readUpTo(it, cap) }
            ReadResult(String(bytes, Charsets.UTF_8), total > bytes.size, total)
        }
        if (direct.isSuccess) return direct
        if (context != null && workspaceRootUri != null) {
            val saf = runCatching {
                val safFile = resolveSafFile(path) ?: throw Exception("SAF file not found")
                val total = safFile.length()
                val bytes = context!!.contentResolver.openInputStream(safFile.uri)?.use { readUpTo(it, cap) }
                    ?: throw Exception("Cannot open SAF input stream")
                ReadResult(String(bytes, Charsets.UTF_8), total > bytes.size, total)
            }
            if (saf.isSuccess) return saf
        }
        return direct
    }

    private fun readUpTo(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buffer = ByteArray(8192)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (n == -1) break
            out.write(buffer, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    fun writeText(filePath: String, content: String): Result<String> {
        val path = resolve(filePath)
        val direct = tryDirectWrite(path, content)
        if (direct.isSuccess) return direct
        if (context != null && workspaceRootUri != null) {
            val saf = trySafWrite(path, content)
            if (saf.isSuccess) return saf
        }
        return direct
    }

    fun exists(filePath: String): Boolean {
        val path = resolve(filePath)
        if (File(path).exists()) return true
        if (context != null && workspaceRootUri != null) {
            val file = resolveSafFile(path) ?: return false
            return file.exists()
        }
        return false
    }

    fun isFile(filePath: String): Boolean {
        val path = resolve(filePath)
        if (File(path).isFile) return true
        if (context != null && workspaceRootUri != null) {
            val file = resolveSafFile(path) ?: return false
            return file.isFile
        }
        return false
    }

    // ==================================================================
    // DIRECT FILESYSTEM
    // ==================================================================

    private fun tryDirectRead(filePath: String): Result<String> {
        return try {
            val file = File(filePath)
            if (!file.exists()) return Result.failure(Exception("File not found: $filePath"))
            Result.success(file.readText())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun tryDirectWrite(filePath: String, content: String): Result<String> {
        return try {
            val file = File(filePath)
            file.parentFile?.mkdirs()
            file.writeText(content)
            Result.success(filePath)
        } catch (_: ErrnoException) {
            Result.failure(Exception("EROFS"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==================================================================
    // SAF fallback
    // ==================================================================

    private fun resolveSafFile(aiFilePath: String): DocumentFile? {
        val rootUri = workspaceRootUri ?: return null
        val relativePath = extractRelativePath(aiFilePath) ?: return null
        val parts = relativePath.split("/").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var current = DocumentFile.fromTreeUri(context!!, rootUri) ?: return null

        for ((i, part) in parts.withIndex()) {
            val isLast = i == parts.lastIndex
            val child = current.findFile(part)
            if (child != null && child.exists()) {
                current = child
            } else if (isLast) {
                val created = current.createFile(detectMimeType(part), part)
                if (created == null || !created.exists()) return null
                current = created
            } else {
                val created = current.createDirectory(part)
                if (created == null || !created.exists()) return null
                current = created
            }
        }
        return current
    }

    private fun trySafRead(filePath: String): Result<String> {
        return try {
            val safFile = resolveSafFile(filePath) ?: return Result.failure(Exception("SAF file not found"))
            val cr = context!!.contentResolver
            cr.openInputStream(safFile.uri)?.use { input ->
                Result.success(input.bufferedReader().readText())
            } ?: Result.failure(Exception("Cannot open SAF input stream"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun trySafWrite(filePath: String, content: String): Result<String> {
        return try {
            val safFile = resolveSafFile(filePath) ?: return Result.failure(Exception("Cannot create SAF file"))
            val cr = context!!.contentResolver
            cr.openOutputStream(safFile.uri)?.use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
            } ?: return Result.failure(Exception("Cannot open SAF output stream"))
            Result.success(filePath)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractRelativePath(aiFilePath: String): String? {
        val rootName = workspaceRootName ?: return null
        return aiFilePath
            .trimStart('/')
            .removePrefix(rootName)
            .trimStart('/')
            .ifBlank { null }
    }

    private fun detectMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "kt", "kts" -> "text/x-kotlin"
            "java" -> "text/x-java-source"
            "py" -> "text/x-python"
            "js", "jsx", "ts", "tsx" -> "text/javascript"
            "html", "htm" -> "text/html"
            "xml" -> "text/xml"
            "json" -> "application/json"
            "css" -> "text/css"
            "md" -> "text/markdown"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            else -> "text/plain"
        }
    }
}
