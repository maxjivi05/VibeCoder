package com.coding.assistant.monitor

import android.app.ActivityManager
import android.content.Context
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import kotlin.math.roundToInt

class ResourceMonitor(private val context: Context) {
    data class Usage(val cpu: Int = 0, val ram: Int = 0, val gpu: Int? = null)

    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val ticksPerSecond = Os.sysconf(OsConstants._SC_CLK_TCK).toDouble().takeIf { it > 0 } ?: 100.0
    private val gpuFiles = listOf(
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/devices/platform/gpu/gpu_busy",
        "/sys/class/misc/mali0/device/utilisation",
        "/sys/kernel/gpu/gpu_busy",
    ).map(::File)

    val usage: Flow<Usage> = flow {
        var ticks = processTicks()
        var time = System.nanoTime()
        var cpu = 0.0
        while (true) {
            emit(Usage(cpu.roundToInt(), ramPercent(), gpuPercent()))
            delay(SAMPLE_MS)
            val nextTicks = processTicks()
            val nextTime = System.nanoTime()
            val busy = (nextTicks - ticks).coerceAtLeast(0) / ticksPerSecond
            val elapsed = (nextTime - time) / 1e9 * cores
            cpu += ((busy / elapsed * 100).coerceIn(0.0, 100.0) - cpu) * 0.6
            ticks = nextTicks
            time = nextTime
        }
    }.flowOn(Dispatchers.IO)

    private fun processTicks(): Long = runCatching {
        val fields = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
        fields[11].toLong() + fields[12].toLong()
    }.getOrDefault(0L)

    private fun ramPercent(): Int {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        return if (memory.totalMem <= 0) 0 else ((memory.totalMem - memory.availMem) * 100 / memory.totalMem).toInt()
    }

    private fun gpuPercent(): Int? = gpuFiles.firstNotNullOfOrNull { file ->
        runCatching { file.readText().trim().takeWhile(Char::isDigit).toInt() }.getOrNull()?.takeIf { it in 0..100 }
    }

    private companion object {
        const val SAMPLE_MS = 1000L
    }
}
