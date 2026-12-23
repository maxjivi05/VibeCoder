package com.coding.assistant.agent

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import com.coding.assistant.Notifications
import com.coding.assistant.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy

class AgentAlerts(private val app: Application) : Application.ActivityLifecycleCallbacks {
    private val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible

    suspend fun watch(agent: AgentLoop) {
        var wasBusy = false
        agent.state.distinctUntilChangedBy { it.busy to it.pendingApproval }.collect { state ->
            val request = state.pendingApproval
            when {
                visible.value -> Unit
                request != null -> show(R.string.approval_needed, request.detail)
                wasBusy && !state.busy ->
                    show(R.string.task_finished, agent.messages.value.lastOrNull()?.content.orEmpty().replace(marks, "").trim())
                else -> manager.cancel(Notifications.ALERT_ID)
            }
            wasBusy = state.busy
        }
    }

    private fun show(title: Int, text: String) {
        val alert = Notifications.builder(app, Notifications.ALERTS)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentTitle(app.getString(title))
            .setContentText(text.lineSequence().firstOrNull().orEmpty().take(MAX_TEXT))
            .build()
        manager.notify(Notifications.ALERT_ID, alert)
    }

    override fun onActivityStarted(activity: Activity) {
        _visible.value = true
        manager.cancel(Notifications.ALERT_ID)
    }

    override fun onActivityStopped(activity: Activity) {
        _visible.value = false
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val MAX_TEXT = 200
        val marks = Regex("""\*\*|`|^#+\s*""")
    }
}
