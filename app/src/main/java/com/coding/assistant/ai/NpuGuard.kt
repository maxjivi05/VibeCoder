package com.coding.assistant.ai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

enum class NpuStatus { IN_USE, SHARED, OFF, NOT_FOUND, NO_ROOM, FAILED, CRASHED }

class NpuGuard(context: Context) {
    private val prefs = context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE)
    private val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime

    enum class Stage { LOAD, REPLY }

    init {
        if (closedByUser(context)) abandon()
    }

    val allowed: Boolean get() = Stage.entries.all { strikes(it) < MAX_STRIKES }

    private fun strikes(stage: Stage): Int = if (prefs.getLong(BUILD, 0) == build) prefs.getInt(stage.name, 0) else 0

    fun enter(stage: Stage) = save(stage, strikes(stage) + 1, open = stage)

    fun leave(stage: Stage) = save(stage, 0)

    fun abandon() {
        val open = prefs.getString(OPEN, null)?.let(Stage::valueOf) ?: return
        save(open, (strikes(open) - 1).coerceAtLeast(0))
    }

    private fun closedByUser(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getHistoricalProcessExitReasons(context.packageName, 0, 1)
            .firstOrNull()?.reason == ApplicationExitInfo.REASON_USER_REQUESTED
    }

    fun reset() {
        prefs.edit().clear().commit()
    }

    private fun save(stage: Stage, count: Int, open: Stage? = null) {
        val edit = prefs.edit()
        Stage.entries.forEach { edit.putInt(it.name, if (it == stage) count else strikes(it)) }
        edit.putString(OPEN, open?.name).putLong(BUILD, build).commit()
    }

    private companion object {
        const val MAX_STRIKES = 2
        const val BUILD = "build"
        const val OPEN = "open"
    }
}
