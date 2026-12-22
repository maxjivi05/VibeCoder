package com.coding.assistant.downloader

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.coding.assistant.Notifications
import com.coding.assistant.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
) {
    enum class Phase { IDLE, DOWNLOADING, VERIFYING }

    val active: Boolean get() = phase != Phase.IDLE
    val progress: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

class ModelDownloadService : Service() {
    private data class Item(val repo: String, val source: String, val fileName: String)

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val downloader = ModelDownloader()
    private val queue = ArrayDeque<Item>()
    private var worker: Job? = null
    private var lastNotified = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notifications.DOWNLOAD_ID, notification(_state.value))
        if (intent?.action == ACTION_CANCEL) {
            finish(DownloadState())
            return START_NOT_STICKY
        }
        val repo = intent?.getStringExtra(EXTRA_REPO)
        val sources = intent?.getStringArrayExtra(EXTRA_SOURCES).orEmpty()
        intent?.getStringArrayExtra(EXTRA_FILES).orEmpty().zip(sources).forEach { (name, source) ->
            if (repo != null) Item(repo, source, name).let { if (it !in queue && it.fileName != _state.value.fileName) queue += it }
        }
        if (worker?.isActive != true) worker = scope.launch { drain() }
        return START_NOT_STICKY
    }

    private suspend fun drain() {
        val dir = File(filesDir, "models").apply { mkdirs() }
        while (true) {
            val item = queue.removeFirstOrNull() ?: break
            val target = File(dir, item.fileName)
            if (target.exists()) continue
            show(DownloadState(DownloadState.Phase.DOWNLOADING, item.fileName))
            try {
                downloader.download(
                    url = "https://huggingface.co/${item.repo}/resolve/main/${item.source}",
                    target = target,
                    onProgress = { bytes, total -> show(DownloadState(DownloadState.Phase.DOWNLOADING, item.fileName, bytes, total)) },
                    onVerify = { show(_state.value.copy(phase = DownloadState.Phase.VERIFYING)) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelDownloader.NotEnoughStorage) {
                finish(DownloadState(error = getString(R.string.not_enough_storage)))
                return
            } catch (e: Exception) {
                finish(DownloadState(error = getString(R.string.download_failed, item.fileName, e.message.orEmpty())))
                return
            }
        }
        finish(DownloadState())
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
        queue.clear()
        _state.value = state
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(state: DownloadState): Notification {
        val percent = (state.progress * 100).toInt()
        val text = if (state.phase == DownloadState.Phase.VERIFYING) getString(R.string.download_verifying)
        else getString(R.string.download_progress, state.fileName, percent)
        return Notifications.builder(this, Notifications.DOWNLOADS, android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.download_title))
            .setContentText(text)
            .setProgress(100, percent, state.total <= 0 || state.phase == DownloadState.Phase.VERIFYING)
            .addAction(0, getString(R.string.cancel), Notifications.serviceIntent(this, cancelIntent(this)))
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        if (_state.value.active) _state.value = DownloadState()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_CANCEL = "cancel"
        private const val EXTRA_REPO = "repo"
        private const val EXTRA_FILES = "files"
        private const val EXTRA_SOURCES = "sources"
        private const val UPDATE_INTERVAL_MS = 400L

        private val _state = MutableStateFlow(DownloadState())
        val state: StateFlow<DownloadState> = _state

        fun startDownload(context: Context, repo: String, sourceByFile: Map<String, String>) {
            val intent = Intent(context, ModelDownloadService::class.java)
                .putExtra(EXTRA_REPO, repo)
                .putExtra(EXTRA_FILES, sourceByFile.keys.toTypedArray())
                .putExtra(EXTRA_SOURCES, sourceByFile.values.toTypedArray())
            ContextCompat.startForegroundService(context, intent)
        }

        private fun cancelIntent(context: Context) =
            Intent(context, ModelDownloadService::class.java).setAction(ACTION_CANCEL)

        fun cancelDownload(context: Context) {
            if (_state.value.active) ContextCompat.startForegroundService(context, cancelIntent(context))
        }

        fun dismissError() {
            if (!_state.value.active) _state.value = DownloadState()
        }
    }
}
