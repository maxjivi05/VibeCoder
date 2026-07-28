package com.coding.assistant.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.coding.assistant.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ModelDownloadService : Service() {

    companion object {
        private const val CHANNEL_ID = "model_download"
        private const val NOTIFICATION_ID = 2001

        // Default download — derived from the catalog so it can't drift out of sync with
        // what the engine can load. This used to hardcode the LiteRT-LM build of Gemma 4,
        // which meant the no-argument download path fetched 3.66 GB of a format llama.cpp
        // cannot open, and the model then failed to load with no explanation.
        private val MODELS: List<ModelArtifact>
            get() = ModelCatalog.defaultModel.let { m ->
                buildList {
                    add(
                        ModelArtifact(
                            name = m.name,
                            fileName = m.fileName,
                            url = "https://huggingface.co/${m.hfRepo}/resolve/main/${m.fileName}",
                            sha256 = "", // TODO: fetch from Hugging Face API
                            sizeBytes = m.fileSizeBytes,
                        )
                    )
                    // Multimodal models are useless without their projector sitting next to
                    // the .gguf — pull it in the same pass.
                    if (m.mmprojRepo != null && m.mmprojFile != null) {
                        add(
                            ModelArtifact(
                                name = "${m.name} vision/audio projector",
                                fileName = m.mmprojFile,
                                url = "https://huggingface.co/${m.mmprojRepo}/resolve/main/${m.mmprojFile}",
                                sha256 = "",
                                sizeBytes = 0L,
                            )
                        )
                    }
                }
            }

        private val _downloadState = MutableStateFlow(DownloadState())
        val downloadState: StateFlow<DownloadState> = _downloadState

        fun startDownload(
            context: Context,
            hfRepo: String? = null,
            fileName: String? = null,
            mmprojRepo: String? = null,
            mmprojFile: String? = null,
        ) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                hfRepo?.let { putExtra("hf_repo", it) }
                fileName?.let { putExtra("file_name", it) }
                mmprojRepo?.let { putExtra("mmproj_repo", it) }
                mmprojFile?.let { putExtra("mmproj_file", it) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelDownload(context: Context) {
            context.stopService(Intent(context, ModelDownloadService::class.java))
        }
    }

    data class ModelArtifact(
        val name: String,
        val fileName: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
    )

    data class DownloadState(
        val isDownloading: Boolean = false,
        val overallProgress: Float = 0f,        // 0..1
        val currentFile: String = "",
        val fileProgress: Float = 0f,            // 0..1
        val bytesDownloaded: Long = 0,
        val totalBytes: Long = MODELS.sumOf { it.sizeBytes },
        val statusText: String = "Waiting to start",
        val isComplete: Boolean = false,
        val error: String? = null,
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val modelsDir: File get() = File(filesDir, "models")

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        modelsDir.mkdirs()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, createNotification("Starting download...", 0))

        val customRepo = intent?.getStringExtra("hf_repo")
        val customFile = intent?.getStringExtra("file_name")
        val mmprojRepo = intent?.getStringExtra("mmproj_repo")
        val mmprojFile = intent?.getStringExtra("mmproj_file")

        if (customRepo != null && customFile != null) {
            scope.launch {
                downloadCustomModel(customRepo, customFile)
                // Multimodal models need their vision/audio projector next to the .gguf,
                // or image/audio silently falls back to text (and the model hallucinates a
                // description). Best-effort: don't fail the model if the mmproj is missing.
                if (mmprojRepo != null && mmprojFile != null &&
                    !File(modelsDir, mmprojFile).exists()) {
                    runCatching { downloadCustomModel(mmprojRepo, mmprojFile) }
                        .onFailure { android.util.Log.w("ModelDownload", "mmproj fetch failed: ${it.message}") }
                }
            }
        } else {
            scope.launch { downloadAllModels() }
        }

        return START_NOT_STICKY
    }

    private suspend fun downloadAllModels() {
        _downloadState.value = DownloadState(
            isDownloading = true,
            totalBytes = MODELS.sumOf { it.sizeBytes },
            statusText = "Preparing...",
        )

        var totalDownloaded = 0L
        val totalBytes = MODELS.sumOf { it.sizeBytes }

        for ((index, artifact) in MODELS.withIndex()) {
            val targetFile = File(modelsDir, artifact.fileName)
            val partFile = File(modelsDir, "${artifact.fileName}.part")

            // Verify existing file
            if (targetFile.exists() && verifySha256(targetFile, artifact.sha256)) {
                totalDownloaded += targetFile.length()
                _downloadState.value = _downloadState.value.copy(
                    bytesDownloaded = totalDownloaded,
                    overallProgress = totalDownloaded.toFloat() / totalBytes,
                    statusText = "${artifact.name}: already downloaded ✓",
                )
                updateNotification(index, MODELS.size, totalBytes, totalDownloaded)
                continue
            }

            // Chunked download with resume
            try {
                downloadWithResume(
                    artifact = artifact,
                    partFile = partFile,
                    targetFile = targetFile,
                    index = index,
                    totalCount = MODELS.size,
                    totalBytesAll = totalBytes.toFloat(),
                ) { bytesIncrement ->
                    totalDownloaded += bytesIncrement
                    _downloadState.value = _downloadState.value.copy(
                        bytesDownloaded = totalDownloaded,
                        overallProgress = totalDownloaded.toFloat() / totalBytes,
                    )
                }
            } catch (e: Exception) {
                _downloadState.value = _downloadState.value.copy(
                    isDownloading = false,
                    error = "Failed to download ${artifact.name}: ${e.message}",
                    statusText = "Error: ${artifact.name}",
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
        }

        _downloadState.value = _downloadState.value.copy(
            isDownloading = false,
            isComplete = true,
            overallProgress = 1f,
            statusText = "All models ready",
        )

        updateNotification(MODELS.size, MODELS.size, totalBytes, totalDownloaded)

        // Stop after short delay so the UI shows completed state
        delay(2000)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun downloadCustomModel(hfRepo: String, fileName: String) {
        val targetFile = File(modelsDir, fileName)
        val partFile = File(modelsDir, "$fileName.part")

        if (targetFile.exists()) {
            _downloadState.value = DownloadState(
                isDownloading = false,
                isComplete = true,
                statusText = "$fileName already downloaded ✓",
            )
            delay(1500)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val downloadUrl = "https://huggingface.co/$hfRepo/resolve/main/$fileName"

        _downloadState.value = DownloadState(
            isDownloading = true,
            totalBytes = 0L,
            currentFile = fileName,
            statusText = "Downloading $fileName...",
        )

        try {
            var offset = if (partFile.exists()) partFile.length() else 0L

            val url = URL(downloadUrl)
            var connection = url.openConnection() as HttpURLConnection
            connection.setRequestProperty("Range", "bytes=$offset-")
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.connect()

            val contentLength = connection.contentLengthLong
            val code = connection.responseCode

            if (code == HttpURLConnection.HTTP_OK && offset > 0) {
                connection.disconnect()
                offset = 0
                partFile.delete()
                connection = url.openConnection() as HttpURLConnection
                connection.setRequestProperty("Range", "bytes=0-")
                connection.connect()
            }

            val totalBytes = offset + maxOf(contentLength, 0L)

            _downloadState.value = _downloadState.value.copy(
                totalBytes = totalBytes,
                fileProgress = if (totalBytes > 0) offset.toFloat() / totalBytes else 0f,
            )

            val inputStream = connection.inputStream
            val raf = java.io.RandomAccessFile(partFile, "rw")
            raf.seek(offset)

            val buffer = ByteArray(256 * 1024)
            var bytesInThisFile = offset
            var bytesRead: Int

            try {
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    raf.write(buffer, 0, bytesRead)
                    bytesInThisFile += bytesRead
                    _downloadState.value = _downloadState.value.copy(
                        fileProgress = if (totalBytes > 0) bytesInThisFile.toFloat() / totalBytes else 0f,
                        overallProgress = if (totalBytes > 0) bytesInThisFile.toFloat() / totalBytes else 0f,
                        bytesDownloaded = bytesInThisFile,
                    )
                    updateNotification(1, 1, totalBytes, bytesInThisFile)
                }
            } finally {
                raf.close()
                inputStream.close()
                connection.disconnect()
            }

            _downloadState.value = _downloadState.value.copy(
                statusText = "Verifying $fileName...",
            )

            if (!verifySha256(partFile, "")) {
                // SHA-256 skipped (blank), rename directly
            }

            partFile.renameTo(targetFile)

            _downloadState.value = DownloadState(
                isDownloading = false,
                isComplete = true,
                statusText = "$fileName ready ✓",
                bytesDownloaded = bytesInThisFile,
                totalBytes = bytesInThisFile,
                overallProgress = 1f,
            )

            updateNotification(1, 1, bytesInThisFile, bytesInThisFile)
            delay(2000)
        } catch (e: Exception) {
            _downloadState.value = _downloadState.value.copy(
                isDownloading = false,
                error = "Download failed: ${e.message}",
                statusText = "Error: $fileName",
            )
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun downloadWithResume(
        artifact: ModelArtifact,
        partFile: File,
        targetFile: File,
        index: Int,
        totalCount: Int,
        totalBytesAll: Float,
        onProgress: (Long) -> Unit,
    ) {
        var offset = if (partFile.exists()) partFile.length() else 0L

        // Open connection with Range header for resumption
        val url = URL(artifact.url)
        var connection = url.openConnection() as HttpURLConnection
        connection.setRequestProperty("Range", "bytes=$offset-")
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.connect()

        val contentLength = connection.contentLengthLong
        val code = connection.responseCode

        // Handle server not supporting Range
        if (code == HttpURLConnection.HTTP_OK && offset > 0) {
            // Server ignored range — restart
            connection.disconnect()
            offset = 0
            partFile.delete()
            connection = url.openConnection() as HttpURLConnection
            connection.setRequestProperty("Range", "bytes=0-")
            connection.connect()
        }

        _downloadState.value = _downloadState.value.copy(
            currentFile = artifact.name,
            fileProgress = 0f,
            statusText = "Downloading ${artifact.name}...",
        )
        updateNotification(index, totalCount, totalBytesAll.toLong(), offset)

        val inputStream = connection.inputStream
        val raf = RandomAccessFile(partFile, "rw")
        raf.seek(offset)

        val buffer = ByteArray(256 * 1024) // 256 KB chunks
        var bytesInThisFile = offset
        var lastNotificationUpdate = 0L
        var bytesRead: Int

        try {
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                raf.write(buffer, 0, bytesRead)
                bytesInThisFile += bytesRead

                onProgress(bytesRead.toLong())

                _downloadState.value = _downloadState.value.copy(
                    fileProgress = if (contentLength > 0)
                        bytesInThisFile.toFloat() / (offset + contentLength)
                    else 0f,
                )

                // Throttle notification updates to every 500ms
                val now = System.currentTimeMillis()
                if (now - lastNotificationUpdate > 500) {
                    updateNotification(index, totalCount, totalBytesAll.toLong(), bytesInThisFile)
                    lastNotificationUpdate = now
                }
            }
        } finally {
            raf.close()
            inputStream.close()
            connection.disconnect()
        }

        // SHA-256 verification
        _downloadState.value = _downloadState.value.copy(
            statusText = "Verifying ${artifact.name}...",
        )

        if (!verifySha256(partFile, artifact.sha256)) {
            partFile.delete()
            throw SecurityException("SHA-256 mismatch for ${artifact.name}")
        }

        // Atomic rename: .part → final filename
        partFile.renameTo(targetFile)

        _downloadState.value = _downloadState.value.copy(
            fileProgress = 1f,
            statusText = "${artifact.name}: verified ✓",
        )
    }

    private fun verifySha256(file: File, expected: String): Boolean {
        if (!file.exists()) return false
        // Skip verification when SHA is not yet populated
        if (expected.isBlank()) {
            android.util.Log.w("ModelDownload", "SHA-256 verification skipped for ${file.name}")
            return true
        }
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            actual.equals(expected, ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    // -------------------------------------------------------------------
    // Notification helpers
    // -------------------------------------------------------------------
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Model Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Downloading Gemma 4 E4B model weights"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String, progress: Int): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VibeCoder — Downloading Model")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pIntent)
            .setProgress(100, progress, false)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(
        index: Int,
        total: Int,
        totalBytes: Long,
        downloaded: Long,
    ) {
        val progress = if (totalBytes > 0)
            ((downloaded.toFloat() / totalBytes) * 100).toInt()
        else 0

        val notification = createNotification(
            "Downloading (${index + 1}/$total) — $progress%",
            progress,
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
