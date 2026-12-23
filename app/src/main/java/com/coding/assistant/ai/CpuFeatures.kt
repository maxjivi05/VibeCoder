package com.coding.assistant.ai

import java.io.File

object CpuFeatures {
    private val needed = listOf("atomics", "asimddp", "lrcpc")

    val supported: Boolean by lazy { runCatching { supports(File("/proc/cpuinfo").readText()) }.getOrDefault(true) }

    fun supports(cpuInfo: String): Boolean {
        val features = cpuInfo.lineSequence().filter { it.startsWith("Features") }
            .map { it.substringAfter(':').trim().split(' ').toSet() }.toList()
        return features.all { it.containsAll(needed) }
    }
}
