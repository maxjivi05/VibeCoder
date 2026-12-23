package com.coding.assistant.downloader

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process

data class DeviceCapabilities(
    val totalRamMb: Int,
    val socName: String,
    val isSnapdragon: Boolean,
    val is64Bit: Boolean,
) {
    fun canRun(model: CatalogModel): Boolean = is64Bit && totalRamMb >= model.minRamMb
}

class DeviceCompatChecker(private val context: Context) {
    fun getCapabilities(): DeviceCapabilities {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val modern = Build.VERSION.SDK_INT >= 31
        val maker = if (modern) Build.SOC_MANUFACTURER else ""
        return DeviceCapabilities(
            totalRamMb = (memory.totalMem / (1024 * 1024)).toInt(),
            socName = if (modern) "$maker ${Build.SOC_MODEL}".trim() else Build.HARDWARE,
            isSnapdragon = isSnapdragon(maker, Build.HARDWARE),
            is64Bit = Process.is64Bit(),
        )
    }

    companion object {
        fun isSnapdragon(maker: String, hardware: String): Boolean =
            maker.equals("QTI", true) || maker.equals("Qualcomm", true) || hardware.startsWith("qcom", true)
    }
}
