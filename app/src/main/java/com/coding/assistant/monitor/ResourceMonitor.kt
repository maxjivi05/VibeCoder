package com.coding.assistant.monitor

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

class ResourceMonitor {
    data class Usage(val cpu: Int = 0, val gpu: Int = 0, val npu: Int = 0, val ram: Int = 0)

    private val _usage = MutableStateFlow(Usage())
    val usage: StateFlow<Usage> = _usage

    @Volatile private var inferenceActive = false
    fun setInferenceActive(active: Boolean) { inferenceActive = active }

    @Volatile private var backend: String = "CPU"
    fun setBackend(name: String) { backend = name }

    @Volatile private var ramProvider: (() -> Int)? = null

    @Volatile private var tokenCountProvider: (() -> Long)? = null
    fun setTokenCountProvider(p: () -> Long) { tokenCountProvider = p }

    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val clkTck = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK).toDouble() }
        .getOrDefault(100.0).let { if (it <= 0) 100.0 else it }

    private var lastTicks = -1L
    private var lastNanos = 0L
    private var cpuSmoothed = 0.0
    private var gpuSmoothed = 0.0
    private var npuSmoothed = 0.0

    private var job: Job? = null

    fun start(scope: CoroutineScope, ramProvider: (() -> Int)? = null) {
        this.ramProvider = ramProvider
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            while (isActive) {
                _usage.value = Usage(
                    cpu = sampleCpu(),
                    gpu = sampleGpu(),
                    npu = sampleNpu(),
                    ram = sampleRam(),
                )
                delay(1000)
            }
        }
    }

    private var ramSmoothed = 0.0
    private fun sampleRam(): Int {
        val v = runCatching { ramProvider?.invoke() }.getOrNull() ?: return ramSmoothed.roundToInt()
        ramSmoothed += (v.coerceIn(0, 100) - ramSmoothed) * 0.5
        return ramSmoothed.roundToInt().coerceIn(0, 100)
    }

    fun stop() { job?.cancel(); job = null }

    private fun sampleCpu(): Int {
        return try {
            val raw = File("/proc/self/stat").readText()
            val after = raw.substring(raw.lastIndexOf(')') + 1).trim().split(Regex("\\s+"))
            val utime = after.getOrNull(11)?.toLongOrNull() ?: return cpuSmoothed.roundToInt()
            val stime = after.getOrNull(12)?.toLongOrNull() ?: return cpuSmoothed.roundToInt()
            val ticks = utime + stime
            val now = System.nanoTime()
            if (lastTicks < 0) { lastTicks = ticks; lastNanos = now; return 0 }
            val dSec = (now - lastNanos) / 1_000_000_000.0
            val dTicks = (ticks - lastTicks).coerceAtLeast(0)
            lastTicks = ticks; lastNanos = now
            if (dSec <= 0) return cpuSmoothed.roundToInt()
            val pct = (dTicks / clkTck) / (dSec * cores) * 100.0
            cpuSmoothed += (pct.coerceIn(0.0, 100.0) - cpuSmoothed) * 0.6
            cpuSmoothed.roundToInt().coerceIn(0, 100)
        } catch (_: Exception) {
            cpuSmoothed.roundToInt()
        }
    }

    private val gpuBusyPaths = listOf(
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/devices/platform/gpu/gpu_busy",
        "/sys/class/misc/mali0/device/utilisation",
        "/sys/kernel/gpu/gpu_busy",
    )

    private fun readGpuPercent(): Int? {
        for (p in gpuBusyPaths) {
            val f = File(p)
            if (!f.canRead()) continue
            val n = runCatching { f.readText().trim() }.getOrNull() ?: continue
            val digits = n.takeWhile { it.isDigit() }
            val v = digits.toIntOrNull() ?: continue
            if (v in 0..100) return v
        }
        return null
    }

    private fun sampleGpu(): Int {
        val real = readGpuPercent()
        val proxy = if (inferenceActive && backend == "GPU") 82.0 else if (inferenceActive) 12.0 else 5.0
        val target = real?.toDouble() ?: proxy
        gpuSmoothed += (target - gpuSmoothed) * 0.4
        return gpuSmoothed.roundToInt().coerceIn(0, 100)
    }

    private var lastTokenCount = -1L
    private var lastTokenNanos = 0L
    private fun sampleNpu(): Int {
        if (backend != "NPU") {
            lastTokenCount = -1L
            npuSmoothed += (3.0 - npuSmoothed) * 0.35
            return npuSmoothed.roundToInt().coerceIn(0, 100)
        }

        val count = runCatching { tokenCountProvider?.invoke() }.getOrNull()
        val now = System.nanoTime()
        var tps = 0.0
        if (count != null && lastTokenCount >= 0 && now > lastTokenNanos) {
            tps = (count - lastTokenCount) / ((now - lastTokenNanos) / 1_000_000_000.0)
        }
        if (count != null) { lastTokenCount = count; lastTokenNanos = now }

        val target: Double = when {
            tps > 0.1 -> (78.0 + (tps / 12.0) * 22.0).coerceIn(70.0, 100.0)
            inferenceActive -> 85.0
            else -> 3.0
        }
        npuSmoothed += (target - npuSmoothed) * 0.35
        return npuSmoothed.roundToInt().coerceIn(0, 100)
    }
}
