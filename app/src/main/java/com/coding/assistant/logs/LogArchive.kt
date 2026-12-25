package com.coding.assistant.logs

import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

object LogArchive {
    private const val MOST_FILES = 200
    private const val MOST_BYTES = 200L * 1024 * 1024
    private val TEXT = setOf("log", "txt", "jsonl", "json", "csv", "out", "")

    fun isZip(file: File): Boolean = file.isFile && file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }

    fun logs(source: File): List<File> = when {
        source.isDirectory -> source.walkTopDown().onEnter { it == source || !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && it.extension.lowercase() in TEXT && it.length() > 0 }.sortedBy { it.path }.take(MOST_FILES).toList()
        else -> listOf(source)
    }

    fun hasLogs(zip: File): Boolean = runCatching {
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            generateSequence { input.nextEntry }.take(MOST_FILES).any { !it.isDirectory && it.name.substringAfterLast('.', "").lowercase() in setOf("log", "jsonl", "txt") }
        }
    }.getOrDefault(false)

    fun unpack(zip: File, into: File, kinds: Set<String> = TEXT): File {
        if (!into.isDirectory && !into.mkdirs()) throw IOException(into.path)
        val root = into.canonicalFile
        var room = MOST_BYTES
        var files = 0
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            while (files < MOST_FILES && room > 0) {
                val entry = input.nextEntry ?: break
                if (entry.isDirectory || entry.name.substringAfterLast('.', "").lowercase() !in kinds) continue
                val target = File(into, entry.name).canonicalFile
                if (!target.startsWith(root) || target == root) continue
                val folder = target.parentFile ?: continue
                if (!folder.isDirectory && !folder.mkdirs()) continue
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (room > 0) {
                        val size = input.read(buffer, 0, minOf(buffer.size.toLong(), room).toInt())
                        if (size < 0) break
                        output.write(buffer, 0, size)
                        room -= size
                    }
                }
                files++
            }
        }
        return into
    }
}
