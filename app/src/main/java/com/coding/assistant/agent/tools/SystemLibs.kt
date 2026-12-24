package com.coding.assistant.agent.tools

import java.io.File
import java.nio.file.Files

object SystemLibs {
    fun linkInto(installed: File, own: File, system: File): File {
        val wanted = installed.listFiles().orEmpty()
            .filter { it.name.endsWith(".so") && Files.isSymbolicLink(it.toPath()) && File(system, it.name).exists() }.map { it.name }.toSet()
        own.mkdirs()
        val present = own.list().orEmpty().toSet()
        (present - wanted).forEach { File(own, it).delete() }
        (wanted - present).forEach { name -> runCatching { Files.createSymbolicLink(File(own, name).toPath(), File(system, name).toPath()) } }
        return own
    }
}
