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
import com.coding.assistant.voice.AudioRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ChatViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as MainApplication
    private val importer = AttachmentImporter(app)
    private val recorder = AudioRecorder(app)

    private var text by mutableStateOf(saved.get<String>(DRAFT).orEmpty())
    var draft: String
        get() = text
        set(value) {
            text = value
            saved[DRAFT] = value
        }
    val attachments = mutableStateListOf<StagedAttachment>()
    var recording by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun import(uri: Uri) {
        viewModelScope.launch {
            try {
                val project = app.agent.workspace.project ?: app.workspaceManager.getBaseDir()
                attachments += withContext(Dispatchers.IO) { importer.import(uri, project) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = app.getString(R.string.attachment_failed, e.message.orEmpty())
            }
        }
    }

    fun startRecording() {
        recording = recorder.start()
        if (!recording) error = app.getString(R.string.recording_failed)
    }

    fun stopRecording() {
        recording = false
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { recorder.stop() }
            if (path != null) attachments += StagedAttachment(path, File(path).name, StagedAttachment.Kind.AUDIO)
            else error = app.getString(R.string.recording_failed)
        }
    }

    fun send() {
        val staged = attachments.toList()
        val text = draft.trim()
        if (text.isEmpty() && staged.isEmpty()) return
        draft = ""
        attachments.clear()
        val media = staged.filter { it.kind != StagedAttachment.Kind.FILE }.map { it.path }
        val request = text.ifEmpty {
            app.getString(
                when {
                    staged.any { it.kind == StagedAttachment.Kind.IMAGE } -> R.string.prompt_image
                    staged.any { it.kind == StagedAttachment.Kind.AUDIO } -> R.string.prompt_audio
                    else -> R.string.prompt_file
                },
            )
        }
        val notes = staged.filter { it.kind == StagedAttachment.Kind.FILE }.joinToString("") { file ->
            if (file.textPreview != null) "\n\nAttached file ${file.path}:\n```\n${file.textPreview}\n```"
            else "\n\nAttached file: ${file.path}"
        }
        app.agent.processUserMessage(request + notes, media) {
            viewModelScope.launch {
                if (draft.isBlank()) draft = text
                attachments.addAll(0, staged.filter { it !in attachments })
            }
        }
    }

    override fun onCleared() {
        if (recording) recorder.stop()
    }

    private companion object {
        const val DRAFT = "draft"
    }
}
