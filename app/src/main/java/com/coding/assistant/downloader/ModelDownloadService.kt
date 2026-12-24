package com.coding.assistant.downloader

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.coding.assistant.MainApplication
import com.coding.assistant.Notifications
import com.coding.assistant.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

data class DownloadState(
    val phase: Phase = Phase.IDLE,
    val fileName: String = "",
    val bytes: Long = 0,
    val total: Long = 0,
    val error: String? = null,
    val group: String = "",
) {
    enum class Phase { IDLE, DOWNLOADING, VERIFYING }

    val active: Boolean get() = phase != Phase.IDLE
    val progress: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

class ModelDownloadService : Service() {
    private data class Item(val group: String, val repo: String, val source: String, val fileName: String)

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val downloader = ModelDownloader()
    private val queue = ArrayDeque<Item>()
    private var worker: Job? = null
    private var restarting: Job? = null
    private var current: Item? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified = 0L
    private var latestStart = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        startForeground(Notifications.DOWNLOAD_ID, notification(_state.value))
        if (intent?.action == ACTION_CANCEL) {
            cancelGroup(intent.getStringExtra(EXTRA_GROUP) ?: current?.group)
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeCoder:download").apply { acquire(MAX_WAKE_MS) }
        }
        val repo = intent?.getStringExtra(EXTRA_REPO)
        val sources = intent?.getStringArrayExtra(EXTRA_SOURCES).orEmpty()
        intent?.getStringArrayExtra(EXTRA_FILES).orEmpty().zip(sources).forEach { (name, source) ->
            if (repo != null) Item(intent?.getStringExtra(EXTRA_GROUP) ?: repo, repo, source, name).let { if (it !in queue && it.fileName != _state.value.fileName) queue += it }
        }
        publishQueue()
        if (worker?.isActive != true && restarting?.isActive != true) worker = scope.launch { drain() }
        return START_NOT_STICKY
    }

    private fun publishQueue() {
        _queued.value = queue.map { it.group }.toSet()
    }

    private fun cancelGroup(group: String?) {
        queue.removeAll { it.group == group }
        publishQueue()
        if (current != null && current?.group != group) return
        val previous = restarting
        restarting = scope.launch {
            previous?.join()
            worker?.cancelAndJoin()
            current = null
            worker = scope.launch { drain() }
        }
    }

    private suspend fun drain() {
        val dir = File(filesDir, "models").apply { mkdirs() }
        var failure: String? = null
        while (true) {
            val item = queue.removeFirstOrNull() ?: break
            current = item
            publishQueue()
            val target = File(dir, item.fileName)
            if (target.exists()) continue
            show(DownloadState(DownloadState.Phase.DOWNLOADING, item.fileName, group = item.group))
            try {
                downloader.downloadWithRetries(
                    url = "https://huggingface.co/${item.repo}/resolve/main/${item.source}",
                    target = target,
                    onProgress = { bytes, total -> show(DownloadState(DownloadState.Phase.DOWNLOADING, item.fileName, bytes, total, group = item.group)) },
                    onVerify = { show(_state.value.copy(phase = DownloadState.Phase.VERIFYING)) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelDownloader.NotEnoughStorage) {
                queue.clear()
                failure = getString(R.string.not_enough_storage)
            } catch (e: Exception) {
                queue.removeAll { it.group == item.group }
                failure = getString(R.string.download_failed, item.fileName, e.message.orEmpty())
            }
        }
        finish(DownloadState(error = failure))
    }

    private fun show(state: DownloadState) {
        val now = System.currentTimeMillis()
        val changed = state.phase != _state.value.phase || state.fileName != _state.value.fileName
        if (!changed && now - lastNotified < UPDATE_INTERVAL_MS) return
        lastNotified = now
        _state.value = state
        getSystemService(NotificationManager::class.java).notify(Notifications.DOWNLOAD_ID, notification(state))
    }

    private fun finish(state: DownloadState) {
        current = null
        publishQueue()
        _state.value = state
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestStart)
    }

    private fun notification(state: DownloadState): Notification {
        val percent = (state.progress * 100).toInt()
        val text = if (state.phase == DownloadState.Phase.VERIFYING) getString(R.string.download_verifying)
        else getString(R.string.download_progress, state.fileName, percent)
        return Notifications.builder(this, Notifications.DOWNLOADS)
            .setContentTitle(getString(R.string.download_title))
            .setContentText(text)
            .setProgress(100, percent, state.total <= 0 || state.phase == DownloadState.Phase.VERIFYING)
            .addAction(0, getString(R.string.cancel), Notifications.serviceIntent(this, cancelIntent(this)))
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = (application as MainApplication).exit.run()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        _queued.value = emptySet()
        if (_state.value.active) _state.value = DownloadState()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_CANCEL = "cancel"
        private const val EXTRA_REPO = "repo"
        private const val EXTRA_GROUP = "group"
        private const val EXTRA_FILES = "files"
        private const val EXTRA_SOURCES = "sources"
        private const val MAX_WAKE_MS = 6L * 60L * 60L * 1000L
        private const val UPDATE_INTERVAL_MS = 400L

        private val _state = MutableStateFlow(DownloadState())
        val state: StateFlow<DownloadState> = _state

        private val _queued = MutableStateFlow<Set<String>>(emptySet())
        val queued: StateFlow<Set<String>> = _queued

        fun startDownload(context: Context, repo: String, sourceByFile: Map<String, String>, group: String = repo) {
            val intent = Intent(context, ModelDownloadService::class.java)
                .putExtra(EXTRA_REPO, repo)
                .putExtra(EXTRA_GROUP, group)
                .putExtra(EXTRA_FILES, sourceByFile.keys.toTypedArray())
                .putExtra(EXTRA_SOURCES, sourceByFile.values.toTypedArray())
            ContextCompat.startForegroundService(context, intent)
        }

        private fun cancelIntent(context: Context) =
            Intent(context, ModelDownloadService::class.java).setAction(ACTION_CANCEL)

        fun cancelDownload(context: Context, group: String? = null) {
            if (!_state.value.active || (group != null && group !in _queued.value && group != _state.value.group)) return
            ContextCompat.startForegroundService(context, cancelIntent(context).apply { group?.let { putExtra(EXTRA_GROUP, it) } })
        }

        fun dismissError() {
            if (!_state.value.active) _state.value = DownloadState()
        }
    }
}
