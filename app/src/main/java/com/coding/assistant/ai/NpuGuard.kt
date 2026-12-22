package com.coding.assistant.ai

import android.content.Context

enum class NpuStatus { IN_USE, SHARED, OFF, NOT_FOUND, NO_ROOM, FAILED, CRASHED }

class NpuGuard(context: Context) {
    private val prefs = context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE)
    private val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime

    enum class Stage { LOAD, REPLY }

    val allowed: Boolean get() = Stage.entries.all { strikes(it) < MAX_STRIKES }

    private fun strikes(stage: Stage): Int = if (prefs.getLong(BUILD, 0) == build) prefs.getInt(stage.name, 0) else 0

    fun enter(stage: Stage) = save(stage, strikes(stage) + 1)

    fun leave(stage: Stage) = save(stage, 0)

    fun reset() {
        prefs.edit().clear().commit()
    }

    private fun save(stage: Stage, count: Int) {
        val edit = prefs.edit()
        Stage.entries.forEach { edit.putInt(it.name, if (it == stage) count else strikes(it)) }
        edit.putLong(BUILD, build).commit()
    }

    private companion object {
        const val MAX_STRIKES = 2
        const val BUILD = "build"
    }
}
