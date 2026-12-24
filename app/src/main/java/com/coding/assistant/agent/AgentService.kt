package com.coding.assistant.agent

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.coding.assistant.MainApplication
import com.coding.assistant.Notifications
import com.coding.assistant.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AgentService : Service() {
    private val scope = MainScope()
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notifications.AGENT_ID, notification())
        val app = application as MainApplication
        val agent = app.agent
        if (intent?.action == ACTION_STOP) {
            app.scheduler.stop()
            app.connectors.cancelSignIn()
            agent.cancelGeneration()
        }
        watcher?.cancel()
        watcher = scope.launch {
            combine(agent.state, app.scheduler.running, app.connectors.signingIn) { state, scheduled, signingIn ->
                state.busy || scheduled.isNotEmpty() || signingIn
            }.first { !it }
            stopSelf(startId)
        }
        if (wakeLock == null) {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeCoder:agent")
            lock.setReferenceCounted(false)
            wakeLock = lock
            scope.launch {
                while (true) {
                    lock.acquire(WAKE_MS)
                    delay(WAKE_MS / 2)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification() = Notifications.builder(this, Notifications.AGENT)
        .setContentTitle(getString(R.string.agent_working))
        .addAction(
            0, getString(R.string.stop),
            Notifications.serviceIntent(this, Intent(this, AgentService::class.java).setAction(ACTION_STOP)),
        )
        .build()

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = (application as MainApplication).exit.run()

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_STOP = "stop"
        private const val WAKE_MS = 20L * 60L * 1000L

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
    }
}
