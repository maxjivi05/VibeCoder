package com.coding.assistant.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.agent.AgentService
import com.coding.assistant.ai.LlamaEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class Scheduler(private val app: MainApplication) {
    private val prefs = app.getSharedPreferences("schedule", Context.MODE_PRIVATE)
    private val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ScheduledTask.serializer())
    private val turns = Mutex()

    private val _tasks = MutableStateFlow(
        runCatching { json.decodeFromString(serializer, prefs.getString(KEY, null) ?: "[]") }.getOrDefault(emptyList()),
    )
    val tasks: StateFlow<List<ScheduledTask>> = _tasks
    private val _running = MutableStateFlow<Set<Long>>(emptySet())
    val running: StateFlow<Set<Long>> = _running

    @Synchronized
    private fun change(transform: (List<ScheduledTask>) -> List<ScheduledTask>) {
        _tasks.update(transform)
        prefs.edit().putString(KEY, json.encodeToString(serializer, _tasks.value)).commit()
    }

    private fun edit(id: Long, transform: (ScheduledTask) -> ScheduledTask) =
        change { list -> list.map { if (it.id == id) transform(it) else it } }

    fun save(task: ScheduledTask) {
        change { list -> if (list.any { it.id == task.id }) list.map { if (it.id == task.id) task else it } else list + task }
        arm(task)
    }

    fun setEnabled(id: Long, on: Boolean) {
        edit(id) { it.copy(enabled = on) }
        _tasks.value.firstOrNull { it.id == id }?.let(::arm)
    }

    fun delete(id: Long) {
        alarms.cancel(alarm(id))
        change { list -> list.filterNot { it.id == id } }
    }

    fun armAll() = _tasks.value.forEach(::arm)

    private fun arm(task: ScheduledTask) {
        val next = task.nextRun()
        if (next == null) alarms.cancel(alarm(task.id))
        else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm(task.id))
    }

    private fun alarm(id: Long): PendingIntent = PendingIntent.getBroadcast(
        app, id.hashCode(), Intent(app, ScheduleReceiver::class.java).setAction(ScheduleReceiver.RUN).putExtra(ScheduleReceiver.ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun fire(id: Long) {
        val task = _tasks.value.firstOrNull { it.id == id && it.enabled } ?: return
        if (task.repeat == Repeat.ONCE) edit(id) { it.copy(enabled = false) } else arm(task)
        run(id)
    }

    fun run(id: Long) {
        if (id in _running.value) return
        _running.update { it + id }
        AgentService.start(app)
        app.scope.launch {
            val failure = try {
                turns.withLock { work(id) }
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            edit(id) { it.copy(lastRun = System.currentTimeMillis(), lastFailed = failure) }
            _running.update { it - id }
            if (failure != null) _tasks.value.firstOrNull { it.id == id }?.let { app.alerts.failed(it.name, failure) }
            if (_running.value.isEmpty() && app.exit.closed) app.exit.run(keepAlerts = true)
        }
    }

    private suspend fun work(id: Long): String? {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return null
        app.startup.join()
        withTimeoutOrNull(WAIT_FOR_USER_MS) { app.agent.state.first { !it.busy } } ?: return app.getString(R.string.schedule_busy)
        if (!app.engine.isInitialized()) {
            val model = app.modelManager.loadable() ?: return app.getString(R.string.chat_no_model)
            app.useModel(model).join()
            val state = app.engine.state.value
            if (state is LlamaEngine.EngineState.Error) return app.getString(R.string.chat_model_error, state.message)
        }
        val before = app.agent.state.value.sessionId
        val turn: Job = app.agent.runScheduled(task)
        val session = app.agent.state.first { it.sessionId != before || turn.isCompleted }.sessionId
        edit(id) { it.copy(lastSession = session) }
        turn.join()
        if (app.alerts.visible.value) app.agent.switchToSession(before)
        return null
    }

    private companion object {
        const val KEY = "tasks"
        const val WAIT_FOR_USER_MS = 60L * 60L * 1000L
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val scheduler = (context.applicationContext as MainApplication).scheduler
        if (intent.action == RUN) scheduler.fire(intent.getLongExtra(ID, 0)) else scheduler.armAll()
    }

    companion object {
        const val RUN = "com.coding.assistant.RUN_SCHEDULED"
        const val ID = "id"
    }
}
