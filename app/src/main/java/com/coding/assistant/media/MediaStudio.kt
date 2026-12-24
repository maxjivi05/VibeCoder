package com.coding.assistant.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.coding.assistant.R
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import com.coding.assistant.ai.CpuFeatures
import com.coding.assistant.downloader.ModelDownloadService
import com.coding.assistant.downloader.RankGoal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class MediaProgress(val name: String, val step: Int = 0, val steps: Int = 0)

data class MediaChoices(val preferred: Map<MediaKind, String> = emptyMap(), val seconds: Map<String, Double> = emptyMap())

class MediaStudio(private val context: Context, private val modelsDir: File, private val ramMb: () -> Int) {
    private val prefs = context.getSharedPreferences("media", Context.MODE_PRIVATE)
    private val libraries = File(context.applicationInfo.nativeLibraryDir)

    private val _progress = MutableStateFlow<MediaProgress?>(null)
    val progress: StateFlow<MediaProgress?> = _progress

    private val _choices = MutableStateFlow(
        MediaChoices(
            MediaKind.entries.mapNotNull { kind -> prefs.getString(kind.name, null)?.let { kind to it } }.toMap(),
            MediaCatalog.models.mapNotNull { model -> prefs.getFloat(SECONDS + model.id, 0f).takeIf { it > 0 }?.let { model.id to it.toDouble() } }.toMap(),
        ),
    )
    val choices: StateFlow<MediaChoices> = _choices

    fun supports(kind: MediaKind): Boolean = CpuFeatures.createsMedia && MediaCatalog.models.any { kind in it.kinds && File(libraries, "lib${it.library}.so").isFile }

    val kinds: List<MediaKind> by lazy { MediaKind.entries.filter(::supports) }

    private fun fileOf(file: MediaFile) = File(modelsDir, file.name)

    private fun missing(model: MediaModel): List<MediaFile> = model.files.filterNot { fileOf(it).length() > 0 }

    fun installed(model: MediaModel): Boolean = missing(model).isEmpty()

    fun started(model: MediaModel): Boolean = model.files.any { fileOf(it).isFile || File(modelsDir, "${it.name}.part").isFile }

    fun sorted(kind: MediaKind, goal: RankGoal): List<MediaModel> = MediaRanking.sorted(kind, ramMb(), goal, choices.value.seconds)

    fun fits(model: MediaModel): Boolean = MediaRanking.fits(model, ramMb())

    fun recommended(kind: MediaKind): MediaModel? = sorted(kind, RankGoal.BEST).firstOrNull(::fits)

    fun bytesLeft(models: List<MediaModel>): Long = models.flatMap(::missing).distinctBy { it.name }.sumOf { it.bytes }

    fun choose(kind: MediaKind): MediaModel? = choices.value.let { MediaRanking.choose(kind, ramMb(), ::installed, it.preferred[kind], it.seconds) }

    fun prefer(kind: MediaKind, model: MediaModel) {
        prefs.edit().putString(kind.name, model.id).apply()
        _choices.update { it.copy(preferred = it.preferred + (kind to model.id)) }
    }

    fun download(model: MediaModel) = missing(model).groupBy { it.repo }.forEach { (repo, files) ->
        ModelDownloadService.startDownload(context, repo, files.associate { it.name to it.source }, model.id)
    }

    fun cancelDownload(model: MediaModel) = ModelDownloadService.cancelDownload(context, model.id)

    fun delete(model: MediaModel, alsoUsed: Set<String>) {
        val shared = MediaCatalog.models.filter { it != model && installed(it) }.flatMap { it.files }.map { it.name } + alsoUsed
        model.files.filter { it.name !in shared }.forEach {
            fileOf(it).delete()
            File(modelsDir, "${it.name}.part").delete()
        }
        prefs.edit().putStringSet(BROKEN, broken().filterNot { it.startsWith("${model.id}:") }.toSet()).apply()
    }

    private fun broken(): Set<String> = prefs.getStringSet(BROKEN, null).orEmpty()

    suspend fun create(request: MediaRequest): File {
        val model = choose(request.kind) ?: throw IOException(context.getString(R.string.media_no_model))
        val file = File(context.cacheDir, "media-${System.nanoTime()}.${request.kind.extension}")
        val plan = MediaPlan.of(model, request, model.files.associate { it.option to fileOf(it).path })
        var problem = context.getString(R.string.media_stopped)
        _progress.value = MediaProgress(model.name)
        try {
            for (processor in Processor.order(model, broken())) {
                val started = System.currentTimeMillis()
                when (val outcome = run(model, plan, processor, file)) {
                    Outcome.Done -> {
                        remember(model, (System.currentTimeMillis() - started) / 1000.0)
                        return file
                    }
                    Outcome.Missing -> Unit
                    is Outcome.Failed -> {
                        problem = outcome.reason
                        if (processor != Processor.CPU) prefs.edit().putStringSet(BROKEN, broken() + Processor.key(model, processor)).apply()
                    }
                }
            }
            throw IOException(problem)
        } catch (e: Throwable) {
            file.delete()
            throw e
        } finally {
            _progress.value = null
        }
    }

    private fun remember(model: MediaModel, seconds: Double) {
        prefs.edit().putFloat(SECONDS + model.id, seconds.toFloat()).apply()
        _choices.update { it.copy(seconds = it.seconds + (model.id to seconds)) }
    }

    private sealed interface Outcome {
        data object Done : Outcome
        data object Missing : Outcome
        data class Failed(val reason: String) : Outcome
    }

    private suspend fun run(model: MediaModel, plan: MediaPlan, processor: Processor, file: File): Outcome = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<Outcome>()
        val answers = Messenger(
            Handler(Looper.getMainLooper()) { message ->
                when (message.what) {
                    MediaService.PROGRESS -> _progress.value = MediaProgress(model.name, message.arg1, message.arg2)
                    MediaService.DONE -> result.complete(Outcome.Done)
                    MediaService.MISSING -> result.complete(Outcome.Missing)
                    else -> result.complete(Outcome.Failed(message.data.getString(MediaService.TEXT).orEmpty()))
                }
                true
            },
        )
        var binder: IBinder? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                binder = service
                val job = Message.obtain().apply {
                    replyTo = answers
                    data = Bundle().apply {
                        putString(MediaService.LIBRARY, model.library)
                        putString(MediaService.PROCESSOR, processor.name)
                        putStringArray(MediaService.KEYS, plan.options.keys.toTypedArray())
                        putStringArray(MediaService.VALUES, plan.options.values.toTypedArray())
                        putString(MediaService.FILE, file.path)
                        putInt(MediaService.WIDTH, plan.width)
                        putInt(MediaService.HEIGHT, plan.height)
                        putInt(MediaService.FPS, plan.fps)
                    }
                }
                runCatching { Messenger(service).send(job) }.onFailure { stopped() }
            }

            override fun onServiceDisconnected(name: ComponentName) = stopped()

            override fun onBindingDied(name: ComponentName) = stopped()

            private fun stopped() {
                result.complete(Outcome.Failed(context.getString(R.string.media_stopped)))
            }
        }
        val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
        if (!context.bindService(Intent(context, MediaService::class.java), connection, flags)) {
            context.unbindService(connection)
            return@withContext Outcome.Failed(context.getString(R.string.media_stopped))
        }
        try {
            result.await()
        } finally {
            context.unbindService(connection)
            withContext(NonCancellable) {
                repeat(GONE_CHECKS) { if (binder?.isBinderAlive == true) delay(GONE_WAIT_MS) }
            }
        }
    }

    private companion object {
        const val SECONDS = "seconds:"
        const val BROKEN = "broken"
        const val GONE_CHECKS = 30
        const val GONE_WAIT_MS = 100L
    }
}
