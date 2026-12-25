package com.coding.assistant.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.Shared
import com.coding.assistant.voice.AudioRecorder
import com.coding.assistant.voice.SpeechEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class PendingWork(val name: String) {
    var stage by mutableStateOf(R.string.media_reading)
    var fraction by mutableStateOf<Float?>(null)
    var job: Job? = null
    val progress = ImportProgress { stage, fraction ->
        this.stage = stage
        this.fraction = fraction
    }
}

class ChatViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    enum class Recording { NONE, ATTACHMENT, DICTATION }

    private val app = application as MainApplication
    private val importer = AttachmentImporter(app, app.logs, app.skillSets, { app.agent.logRoom }, { app.modelManager.hears(app.engine.currentModelPath) }, ::transcribe)
    private val recorder = AudioRecorder(app)

    private var text by mutableStateOf(saved.get<String>(DRAFT).orEmpty())
    var draft: String
        get() = text
        set(value) {
            text = value
            saved[DRAFT] = value
        }
    val attachments = mutableStateListOf<StagedAttachment>()
    val pending = mutableStateListOf<PendingWork>()
    var recording by mutableStateOf(Recording.NONE)
        private set
    var speechPrompt by mutableStateOf<CompletableDeferred<Boolean>?>(null)
        private set
    var error by mutableStateOf<String?>(null)

    private val project: File get() = app.agent.workspace.project ?: app.workspaceManager.getBaseDir()

    private fun work(name: String, failure: Int = R.string.attachment_failed, block: suspend (ImportProgress) -> Unit) {
        val item = PendingWork(name)
        pending += item
        item.job = viewModelScope.launch {
            try {
                block(item.progress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = app.getString(failure, e.message.orEmpty())
            } finally {
                pending -= item
            }
        }
    }

    fun import(uri: Uri) = work(app.getString(R.string.media_reading)) { progress ->
        attachments += withContext(Dispatchers.IO) { importer.import(uri, project, progress) }
    }

    fun take(shared: Shared) {
        shared.files.forEach(::import)
        if (shared.text.isNotBlank()) draft = listOf(draft.trimEnd(), shared.text).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private suspend fun transcribe(wav: File, progress: ImportProgress): List<SpeechEngine.Line>? {
        if (!speechReady(progress)) return null
        progress.at(R.string.speech_transcribing)
        return app.transcriber.transcribe(wav) { progress.at(R.string.speech_transcribing, it) }
    }

    private suspend fun speechReady(progress: ImportProgress): Boolean = withContext(Dispatchers.Main) {
        app.transcriber.requireSupport()
        val model = app.transcriber.model
        if (app.transcriber.installed(model)) return@withContext true
        val prompt = speechPrompt ?: CompletableDeferred<Boolean>().also { speechPrompt = it }
        if (!prompt.await()) return@withContext false
        progress.at(R.string.speech_downloading)
        app.transcriber.download(model) { progress.at(R.string.speech_downloading, it) }
    }

    fun answerSpeechPrompt(accepted: Boolean) {
        speechPrompt?.complete(accepted)
        speechPrompt = null
    }

    fun startRecording(kind: Recording) {
        if (kind == Recording.DICTATION && !app.transcriber.installed(app.transcriber.model)) {
            work(app.getString(R.string.voice_input), R.string.speech_failed) { speechReady(it) }
            return
        }
        recording = if (recorder.start()) kind else Recording.NONE
        if (recording == Recording.NONE) error = app.getString(R.string.recording_failed)
    }

    fun stopRecording() {
        val kind = recording
        recording = Recording.NONE
        val dictated = kind == Recording.DICTATION
        work(
            app.getString(if (dictated) R.string.voice_input else R.string.attach_record),
            if (dictated) R.string.speech_failed else R.string.attachment_failed,
        ) { progress ->
            val wav = withContext(Dispatchers.IO) { recorder.stop() }?.let(::File)
                ?: throw IOException(app.getString(R.string.recording_failed))
            if (!dictated) {
                attachments += withContext(Dispatchers.IO) { importer.audio(wav, wav.name, project, progress) }
                return@work
            }
            try {
                val said = transcribe(wav, progress).orEmpty().joinToString(" ") { it.text }
                if (said.isEmpty()) error = app.getString(R.string.speech_nothing)
                else draft = listOf(draft.trimEnd(), said).filter { it.isNotEmpty() }.joinToString(" ")
            } finally {
                wav.delete()
            }
        }
    }

    fun send() {
        val path = app.engine.currentModelPath
        val sees = app.modelManager.projectorFor(path) != null
        if (!sees && attachments.any { it.kind == StagedAttachment.Kind.IMAGE }) {
            error = app.getString(R.string.images_unsupported)
            return
        }
        val late = attachments.filter { it.kind == StagedAttachment.Kind.AUDIO && it.transcript == null }
        if (late.isEmpty() || app.modelManager.hears(path)) return dispatch(sees)
        work(late.first().name) { progress ->
            late.forEach { item ->
                val ready = withContext(Dispatchers.IO) { importer.withTranscript(item, project, progress) }
                val index = attachments.indexOf(item)
                if (index >= 0) attachments[index] = ready
            }
            dispatch(sees)
        }
    }

    private fun dispatch(sees: Boolean) {
        val staged = attachments.toList()
        val text = draft.trim()
        if (text.isEmpty() && staged.isEmpty()) return
        draft = ""
        attachments.clear()
        val videos = staged.count { it.kind == StagedAttachment.Kind.VIDEO }
        val limit = if (sees && videos > 0) (app.engine.contextTokens / FRAME_SHARE / videos).coerceIn(1, MAX_FRAMES) else 0
        val frames = staged.associateWith { it.shownFrames(limit) }
        val media = staged.flatMap { item ->
            when {
                item.kind == StagedAttachment.Kind.IMAGE -> listOf(item.path)
                item.kind == StagedAttachment.Kind.AUDIO && item.transcript == null -> listOf(item.path)
                else -> frames.getValue(item).map { it.path }
            }
        }
        val request = text.ifEmpty {
            app.getString(
                when {
                    staged.any { it.kind == StagedAttachment.Kind.VIDEO } -> R.string.prompt_video
                    staged.any { it.kind == StagedAttachment.Kind.IMAGE } -> R.string.prompt_image
                    staged.any { it.kind == StagedAttachment.Kind.AUDIO } -> R.string.prompt_audio
                    staged.any { it.isLog } -> R.string.prompt_log
                    else -> R.string.prompt_file
                },
            )
        }
        app.agent.processUserMessage(request + staged.joinToString("") { it.note(frames.getValue(it)) }, media) {
            viewModelScope.launch {
                if (draft.isBlank()) draft = text
                attachments.addAll(0, staged.filter { it !in attachments })
            }
        }
    }

    override fun onCleared() {
        if (recording != Recording.NONE) recorder.stop()
    }

    private companion object {
        const val DRAFT = "draft"
        const val MAX_FRAMES = 8
        const val FRAME_SHARE = 2_000
    }
}
