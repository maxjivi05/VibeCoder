package com.coding.assistant.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream

class AudioCaptureService : Service() {

    companion object {
        private const val CHANNEL_ID = "voice_capture"
        private const val NOTIFICATION_ID = 1001
        const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_MS = 30
        val FRAME_SIZE = SAMPLE_RATE * FRAME_MS / 1000

        var isRecording = false
            private set

        var isPaused = false
            private set

        private val _audioLevel = MutableStateFlow(0f)
        val audioLevel: StateFlow<Float> = _audioLevel

        private val _vadState = MutableStateFlow(VADProcessor.VADState())
        val vadState: StateFlow<VADProcessor.VADState> = _vadState

        private val _utteranceReady = MutableSharedFlow<ShortArray>(
            replay = 0,
            extraBufferCapacity = 2,
        )
        val utteranceReady: SharedFlow<ShortArray> = _utteranceReady

        private var currentFile: File? = null
        private var wakeLock: PowerManager.WakeLock? = null

        fun startCapture(context: Context): Boolean {
            if (isRecording) return false
            val intent = Intent(context, AudioCaptureService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return true
        }

        fun stopCapture(context: Context) {
            val intent = Intent(context, AudioCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun pauseCapture(context: Context) {
            val intent = Intent(context, AudioCaptureService::class.java).apply {
                action = ACTION_PAUSE
            }
            context.startService(intent)
        }

        fun resumeCapture(context: Context) {
            val intent = Intent(context, AudioCaptureService::class.java).apply {
                action = ACTION_RESUME
            }
            context.startService(intent)
        }

        private const val ACTION_START = "com.coding.assistant.START_AUDIO"
        private const val ACTION_STOP = "com.coding.assistant.STOP_AUDIO"
        private const val ACTION_PAUSE = "com.coding.assistant.PAUSE_AUDIO"
        private const val ACTION_RESUME = "com.coding.assistant.RESUME_AUDIO"
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var audioRecord: AudioRecord? = null
    private var captureJob: Job? = null

    private val vad = VADProcessor(
        sampleRate = SAMPLE_RATE,
        frameMs = FRAME_MS,
        silenceThresholdMs = 500,
        energyThresholdDb = 12f,
        spectralTiltThreshold = 0.6f,
    )

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        setupVADCallback()
    }

    private fun setupVADCallback() {
        vad.setOnUtteranceReady { audio ->
            _utteranceReady.tryEmit(audio)
            scope.launch {
                saveUtteranceToFile(audio)
            }
        }
    }

    private suspend fun saveUtteranceToFile(audio: ShortArray) {
        try {
            val pcmFile = File(cacheDir, "voice_utterance_${System.currentTimeMillis()}.pcm")
            currentFile = pcmFile
            FileOutputStream(pcmFile).use { output ->
                val byteBuf = ByteArray(audio.size * 2)
                shortsToBytes(audio, byteBuf)
                output.write(byteBuf)
            }
        } catch (_: Exception) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, createNotification())
                acquireWakeLock()
                startCapturing()
            }
            ACTION_STOP -> {
                stopCapturing()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_PAUSE -> {
                isPaused = true
                updateNotification("Paused — tap to resume")
            }
            ACTION_RESUME -> {
                isPaused = false
                updateNotification("VAD active — speaking will trigger inference")
            }
        }
        return START_STICKY
    }

    private fun startCapturing() {
        isRecording = true
        isPaused = false
        vad.reset()

        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT
        ).coerceAtLeast(FRAME_SIZE * 2)

        audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize,
            )
        } catch (e: SecurityException) {
            isRecording = false
            return
        }

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            isRecording = false
            audioRecord?.release()
            audioRecord = null
            return
        }

        audioRecord?.startRecording()

        captureJob = scope.launch {
            val frameBuffer = ShortArray(FRAME_SIZE)

            while (isActive && isRecording) {
                if (isPaused) {
                    _audioLevel.value = 0f
                    delay(100)
                    continue
                }

                val read = audioRecord?.read(frameBuffer, 0, FRAME_SIZE) ?: -1
                if (read < FRAME_SIZE) {
                    delay(1)
                    continue
                }

                // Normalize audio level for UI waveform
                val peak = frameBuffer.maxOf { abs(it.toFloat()).coerceAtLeast(1f) }
                _audioLevel.value = (peak / Short.MAX_VALUE.toFloat()).coerceIn(0f, 1f)

                vad.processFrame(frameBuffer)
                _vadState.value = vad.state.value
            }

            _audioLevel.value = 0f
        }
    }

    private fun stopCapturing() {
        isRecording = false
        captureJob?.cancel()
        captureJob = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        audioRecord?.release()
        audioRecord = null
        _audioLevel.value = 0f
    }

    // ==================================================================
    // NOTIFICATIONS
    // ==================================================================

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Voice Capture",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Microphone active for VibeCoding voice mode"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VibeCoder Voice Mode")
            .setContentText("VAD active — speaking will trigger inference")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VibeCoder Voice Mode")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification)
    }

    // ==================================================================
    // WAKE LOCK
    // ==================================================================

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "VibeCoder:AudioCapture",
            ).apply {
                acquire(30_000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.release()
            wakeLock = null
        } catch (_: Exception) {}
    }

    // ==================================================================
    // UTILITY
    // ==================================================================

    private fun shortsToBytes(shorts: ShortArray, bytes: ByteArray) {
        for (i in shorts.indices) {
            val s = shorts[i].toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = (s shr 8 and 0xFF).toByte()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        stopCapturing()
        releaseWakeLock()
        super.onDestroy()
    }
}
