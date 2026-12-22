package com.coding.assistant.ai

import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

object HexagonArchive {
    fun unpack(archive: InputStream, target: File) {
        ZipInputStream(XZInputStream(archive.buffered())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(target, File(entry.name).name)
                out.outputStream().use { zip.copyTo(it) }
                out.setReadable(true, false)
            }
        }
    }
}
