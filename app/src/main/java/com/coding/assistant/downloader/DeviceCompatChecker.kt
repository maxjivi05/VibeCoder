package com.coding.assistant.downloader

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process

data class DeviceCapabilities(
    val totalRamMb: Int,
    val availableRamMb: Int,
    val socName: String,
    val socManufacturer: String,
    val hasNpu: Boolean,
    val androidApiLevel: Int,
    val is64Bit: Boolean,
)

class DeviceCompatChecker(private val context: Context) {

    fun getCapabilities(): DeviceCapabilities {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)

        val totalRamMb = (mi.totalMem / (1024 * 1024)).toInt()
        val availableRamMb = (mi.availMem / (1024 * 1024)).toInt()

        val socName = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL
                      else "${Build.HARDWARE}/${Build.BOARD}"
        val socManufacturer = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER
                              else ""

        val hasNpu = detectNpu(socManufacturer, socName)

        return DeviceCapabilities(
            totalRamMb = totalRamMb,
            availableRamMb = availableRamMb,
            socName = socName,
            socManufacturer = socManufacturer,
            hasNpu = hasNpu,
            androidApiLevel = Build.VERSION.SDK_INT,
            is64Bit = Process.is64Bit(),
        )
    }

    fun isCompatible(model: CatalogModel, caps: DeviceCapabilities = getCapabilities()): Compatibility {
        val ramOk = caps.totalRamMb >= model.minRamMb
        val enoughFreeRam = caps.availableRamMb >= (model.minRamMb * 0.5).toInt()

        if (!ramOk) {
            return Compatibility(
                compatible = false,
                reason = "Need ${model.minRamMb}MB RAM, have ${caps.totalRamMb}MB",
                score = 0.1f,
            )
        }

        var score = 0.5f
        val reasons = mutableListOf<String>()

        if (enoughFreeRam) {
            score += 0.2f
            reasons.add("Enough free RAM")
        }

        val npuSupport = model.supportedBackends.contains("NPU")
        if (npuSupport && caps.hasNpu) {
            score += 0.3f
            reasons.add("NPU acceleration available")
        }

        if (caps.androidApiLevel >= 35) {
            score += 0.1f
        }

        if (caps.is64Bit) {
            score += 0.1f
        }

        return Compatibility(
            compatible = true,
            reason = reasons.joinToString(", ").ifEmpty { "Compatible" },
            score = score.coerceIn(0f, 1f),
        )
    }

    fun bestForDevice(): List<CatalogModel> {
        val caps = getCapabilities()
        return ModelCatalog.models
            .map { it to isCompatible(it, caps) }
            .filter { (_, compat) -> compat.compatible }
            .sortedByDescending { (_, compat) -> compat.score }
            .map { (model, _) -> model }
    }

    private fun detectNpu(manufacturer: String, soc: String): Boolean {
        if (manufacturer.isBlank()) {
            return when {
                Build.HARDWARE.contains("qcom") || Build.HARDWARE.contains("qualcomm") -> true
                Build.HARDWARE.contains("mt") || Build.HARDWARE.contains("mediatek") -> true
                Build.HARDWARE.contains("exynos") -> true
                Build.HARDWARE.contains("google") || Build.HARDWARE.contains("tensor") -> true
                soc.contains("SM") && soc.length in 5..9 -> true
                else -> false
            }
        }

        return when (manufacturer.lowercase()) {
            "qualcomm" -> true
            "mediatek" -> true
            "samsung" -> true
            "google" -> true
            "apple" -> true
            "intel" -> true
            else -> false
        }
    }
}

data class Compatibility(
    val compatible: Boolean,
    val reason: String,
    val score: Float,
)
