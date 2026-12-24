package com.coding.assistant

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.system.Os
import com.coding.assistant.agent.AgentService
import com.coding.assistant.downloader.ModelDownloadService
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class AppExit(private val app: MainApplication) {
    private val running = AtomicBoolean()
    private val activities = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val idleAlarm = PendingIntent.getBroadcast(
        app, 0, Intent(app, IdleReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val closed: Boolean get() = activities.appTasks.isEmpty()

    fun run(keepAlerts: Boolean = false) {
        if (!running.compareAndSet(false, true)) return
        app.engine.closing()
        unloadWhenIdle(false)
        app.stopService(Intent(app, ModelDownloadService::class.java))
        activities.appTasks.forEach { it.finishAndRemoveTask() }
        app.scope.launch {
            val teardown = listOf(launch { app.agent.stopAndWait(exiting = true) }, launch { app.engine.release() })
            withTimeoutOrNull(TEARDOWN_MS) { teardown.joinAll() }
            app.stopService(Intent(app, AgentService::class.java))
            killChildren()
            if (!keepAlerts) (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
            if (closed) Process.killProcess(Process.myPid())
            running.set(false)
        }
    }

    fun unloadWhenIdle(idle: Boolean) {
        if (idle) {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + IDLE_MS, idleAlarm)
        } else alarms.cancel(idleAlarm)
    }

    private fun killChildren() {
        File("/proc").list().orEmpty().mapNotNull(String::toIntOrNull)
            .filter { it != Process.myPid() && runCatching { Os.stat("/proc/$it").st_uid }.getOrNull() == Process.myUid() }
            .forEach(Process::killProcess)
    }

    private companion object {
        const val TEARDOWN_MS = 8_000L
        const val IDLE_MS = 10L * 60L * 1000L
    }
}

class IdleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as MainApplication
        if (app.scheduler.running.value.isNotEmpty()) return
        if (app.exit.closed) return app.exit.run()
        val result = goAsync()
        app.scope.launch {
            try {
                app.unloadIfIdle()
            } finally {
                result.finish()
            }
        }
    }
}
