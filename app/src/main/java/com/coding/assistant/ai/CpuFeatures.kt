package com.coding.assistant.ai

import java.io.File

object CpuFeatures {
    private val needed = listOf("atomics", "asimddp", "lrcpc")

    private val neededToCreate = needed + "asimdhp"

    val supported: Boolean by lazy { has(needed) }
    val createsMedia: Boolean by lazy { has(neededToCreate) }

    private fun has(features: List<String>) = runCatching { supports(File("/proc/cpuinfo").readText(), features) }.getOrDefault(true)

    fun supports(cpuInfo: String, wanted: List<String> = needed): Boolean {
        val features = cpuInfo.lineSequence().filter { it.startsWith("Features") }
            .map { it.substringAfter(':').trim().split(' ').toSet() }.toList()
        return features.all { it.containsAll(wanted) }
    }
}
