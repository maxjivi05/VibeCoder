package com.coding.assistant

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

object SafeDelete {
    fun tree(target: File, inside: File) {
        val root = target.absoluteFile.toPath().normalize()
        val parent = root.parent?.toRealPath() ?: throw IOException("Refusing to delete $target")
        val allowed = inside.toPath().toRealPath()
        val real = parent.resolve(root.fileName)
        if (real == allowed || !real.startsWith(allowed)) {
            throw IOException("Refusing to delete $target: it is outside $inside")
        }
        if (!Files.exists(real, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(real, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
