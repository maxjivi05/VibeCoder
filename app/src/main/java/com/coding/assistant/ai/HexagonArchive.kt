package com.coding.assistant.ai

import android.content.Context
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

object HexagonArchive {
    fun install(context: Context, name: String): File {
        val dir = File(context.filesDir, name).apply { mkdirs() }
        val stamp = File(dir, "installed")
        val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (stamp.isFile && stamp.readText() == build) return dir
        dir.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
        unpack(context.assets.open("$name.zip.xz"), dir)
        stamp.writeText(build)
        return dir
    }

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
