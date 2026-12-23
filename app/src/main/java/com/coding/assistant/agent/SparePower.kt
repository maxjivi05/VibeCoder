package com.coding.assistant.agent

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

class SparePower(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)

    fun canSpare(): Boolean {
        val cool = Build.VERSION.SDK_INT < 29 || power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE
        val charged = battery.isCharging || battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) > LOW_BATTERY
        return cool && charged && !power.isPowerSaveMode
    }

    private companion object {
        const val LOW_BATTERY = 25
    }
}
