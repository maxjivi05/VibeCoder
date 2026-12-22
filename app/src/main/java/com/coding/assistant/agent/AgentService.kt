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

class AgentService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notifications.AGENT_ID, notification())
        val agent = (application as MainApplication).agent
        if (intent?.action == ACTION_STOP) agent.cancelGeneration()
        if (!agent.state.value.busy) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeCoder:agent")
                .apply { acquire(MAX_WAKE_MS) }
        }
        return START_NOT_STICKY
    }

    private fun notification() = Notifications.builder(this, Notifications.AGENT, android.R.drawable.stat_notify_sync)
        .setContentTitle(getString(R.string.agent_working))
        .addAction(
            0, getString(R.string.stop),
            Notifications.serviceIntent(this, Intent(this, AgentService::class.java).setAction(ACTION_STOP)),
        )
        .build()

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_STOP = "stop"
        private const val MAX_WAKE_MS = 60L * 60L * 1000L

        fun setRunning(context: Context, running: Boolean) {
            val intent = Intent(context, AgentService::class.java)
            if (running) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
        }
    }
}
