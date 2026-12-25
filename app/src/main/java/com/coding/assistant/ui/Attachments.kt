package com.coding.assistant.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.coding.assistant.R
import com.coding.assistant.SafeDelete
import com.coding.assistant.logs.LogArchive
import com.coding.assistant.logs.LogReader
import com.coding.assistant.skills.SkillSets
import com.coding.assistant.voice.MediaReader
import com.coding.assistant.voice.SpeechEngine
import com.coding.assistant.voice.Transcriber
import com.coding.assistant.voice.Wav
import com.coding.assistant.workspace.GitInfo
import com.coding.assistant.workspace.StoragePaths
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer

data class StagedAttachment(
    val path: String,
    val name: String,
    val kind: Kind,
    val textPreview: String? = null,
    val durationMs: Long = 0,
    val frames: List<MediaReader.Frame> = emptyList(),
    val transcript: Transcript? = null,
    val isLog: Boolean = false,
) {
    enum class Kind { IMAGE, AUDIO, VIDEO, FILE }

    data class Transcript(val path: String, val preview: String)

    fun discard() {
        val own = if (kind == Kind.VIDEO) frames.map { it.path } else listOf(path)
        (own + listOfNotNull(transcript?.path?.takeIf { it.isNotEmpty() })).forEach { File(it).run { if (isDirectory) runCatching { SafeDelete.tree(this, parentFile!!) } else delete() } }
    }

    fun shownFrames(limit: Int): List<MediaReader.Frame> =
        if (frames.size <= limit) frames else List(limit) { frames[(2 * it + 1) * frames.size / (2 * limit)] }

    fun note(framesShown: List<MediaReader.Frame>): String = when (kind) {
        Kind.IMAGE -> ""
        Kind.FILE -> "\n\nAttached file $path" + quoted(textPreview)
        Kind.AUDIO -> transcript?.let { "\n\nAttached audio $name (${Transcriber.clock(durationMs)}). ${heard(it)}" }.orEmpty()
        Kind.VIDEO -> buildString {
            append("\n\nAttached video $name (${Transcriber.clock(durationMs)}). ")
            append(transcript?.let(::heard) ?: "Its sound was not transcribed.")
            if (framesShown.isNotEmpty()) {
                append("\nThe attached pictures are frames of this video, in order, taken at ")
                append(framesShown.joinToString { Transcriber.clock(it.atMs) } + ".")
            }
        }
    }

    private fun heard(transcript: Transcript): String =
        if (transcript.preview.isEmpty()) "No speech was heard in it."
        else "Transcript of its sound, complete in ${transcript.path}" + quoted(transcript.preview)

    private fun quoted(text: String?): String = if (text == null) "" else ":\n```\n$text\n```"
}

class ImportProgress(private val report: (stage: Int, fraction: Float?) -> Unit) {
    fun at(stage: Int, fraction: Float? = null) = report(stage, fraction)
}

class AttachmentImporter(
    private val context: Context,
    private val logs: LogReader,
    private val skillSets: SkillSets,
    private val logRoom: () -> Int,
    private val hears: () -> Boolean,
    private val transcribe: suspend (wav: File, progress: ImportProgress) -> List<SpeechEngine.Line>?,
) {
    private val media = MediaReader(context)

    suspend fun import(uri: Uri, filesTo: File, progress: ImportProgress): StagedAttachment {
        val name = displayName(uri)
        val type = context.contentResolver.getType(uri).orEmpty()
        val attachments = File(context.filesDir, "attachments")
        return when (kindOf(name, type, head(uri))) {
            StagedAttachment.Kind.IMAGE -> {
                val target = unique(attachments, name.substringBeforeLast('.') + ".jpg")
                saveImage(uri, target)
                StagedAttachment(target.path, name, StagedAttachment.Kind.IMAGE)
            }
            StagedAttachment.Kind.VIDEO -> video(uri, name, attachments, filesTo, progress)
            StagedAttachment.Kind.AUDIO -> {
                val wav = unique(attachments, name.substringBeforeLast('.') + ".wav")
                try {
                    progress.at(R.string.media_reading)
                    if (!media.extractAudio(uri, wav) { progress.at(R.string.media_reading, it) }) throw IOException(context.getString(R.string.media_no_sound))
                    audio(wav, name, filesTo, progress)
                } catch (e: Throwable) {
                    wav.delete()
                    throw e
                }
            }
            StagedAttachment.Kind.FILE -> {
                val file = copy(uri, imported(filesTo, name))
                logOf(file, name) ?: StagedAttachment(file.path, name, StagedAttachment.Kind.FILE, preview(file))
            }
        }
    }

    private suspend fun logOf(file: File, name: String): StagedAttachment? {
        val source = if (LogArchive.isZip(file) && LogArchive.hasLogs(file)) LogArchive.unpack(file, unique(file.parentFile!!, "${file.nameWithoutExtension}-logs")) else file
        skillSets.suggest { logs.belongsTo(it, name, source) }
        if (logs.isLog(source)) return StagedAttachment(source.path, name, StagedAttachment.Kind.FILE, logs.review(name, source, logRoom()).text, isLog = true)
        if (source != file) SafeDelete.tree(source, source.parentFile!!)
        return null
    }

    suspend fun audio(wav: File, name: String, filesTo: File, progress: ImportProgress): StagedAttachment {
        val duration = Wav.durationMs(wav)
        val item = StagedAttachment(wav.path, name, StagedAttachment.Kind.AUDIO, durationMs = duration)
        return if (hears() && duration <= DIRECT_AUDIO_MS) item else withTranscript(item, filesTo, progress)
    }

    suspend fun withTranscript(item: StagedAttachment, filesTo: File, progress: ImportProgress): StagedAttachment {
        val lines = transcribe(File(item.path), progress) ?: throw IOException(context.getString(R.string.speech_needed))
        return item.copy(transcript = save(lines, item.name, filesTo)).also { File(item.path).delete() }
    }

    private suspend fun video(uri: Uri, name: String, attachments: File, filesTo: File, progress: ImportProgress): StagedAttachment {
        progress.at(R.string.media_reading)
        val stem = name.substringBeforeLast('.')
        val (duration, frames) = media.frames(uri, FRAMES) { unique(attachments, "$stem-${it + 1}.jpg") }
        val wav = File.createTempFile("video", ".wav", context.cacheDir)
        try {
            val hasSound = media.extractAudio(uri, wav) { progress.at(R.string.media_reading, it) }
            if (!hasSound && frames.isEmpty()) throw IOException(context.getString(R.string.import_cannot_open))
            val lines = if (hasSound) transcribe(wav, progress) else emptyList()
            return StagedAttachment(
                "$uri#${System.nanoTime()}", name, StagedAttachment.Kind.VIDEO, durationMs = duration, frames = frames,
                transcript = lines?.let { save(it, name, filesTo) },
            )
        } catch (e: Throwable) {
            frames.forEach { File(it.path).delete() }
            throw e
        } finally {
            wav.delete()
        }
    }

    private fun save(lines: List<SpeechEngine.Line>, name: String, filesTo: File): StagedAttachment.Transcript {
        val text = Transcriber.format(lines)
        if (text.isEmpty()) return StagedAttachment.Transcript("", "")
        val file = imported(filesTo, "$name.txt")
        file.writeText(text)
        return StagedAttachment.Transcript(file.path, text.take(MAX_PREVIEW))
    }

    private fun displayName(uri: Uri): String {
        return StoragePaths.nameOf(context, uri).substringAfterLast('/').replace(Regex("[^\\w .()+-]"), "_").trim().trimStart('.')
            .ifEmpty { "file_${System.currentTimeMillis()}" }
    }

    private fun unique(dir: File, name: String): File {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException(dir.path)
        val base = name.substringBeforeLast('.')
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(0) { it + 1 }
            .map { File(dir, if (it == 0) name else "$base-$it$extension") }
            .first { !it.exists() }
    }

    private fun imported(project: File, name: String): File =
        unique(File(project, StoragePaths.IMPORTS), name).also(GitInfo::exclude)

    private fun head(uri: Uri): ByteArray = open(uri).use { input ->
        val buffer = ByteArray(PROBE_BYTES)
        var size = 0
        while (size < buffer.size) {
            val n = input.read(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        buffer.copyOf(size)
    }

    private fun open(uri: Uri) =
        context.contentResolver.openInputStream(uri) ?: throw IOException(context.getString(R.string.import_cannot_open))

    private fun copy(uri: Uri, target: File): File {
        open(uri).use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    private fun preview(file: File): String? {
        if (file.length() !in 1..MAX_TEXT_BYTES) return null
        val text = file.readText()
        return if ('\u0000' in text) null else text.take(MAX_PREVIEW)
    }

    private fun saveImage(uri: Uri, target: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_SIDE) }
        val bitmap = open(uri).use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException(context.getString(R.string.import_cannot_open))
        val degrees = runCatching { open(uri).use { rotation(ExifInterface(it)) } }.getOrDefault(0f)
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
        val matrix = Matrix().apply { postScale(scale, scale); postRotate(degrees) }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        target.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    }

    private fun rotation(exif: ExifInterface): Float =
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

    companion object {
        private val IMAGES = setOf("jpg", "jpeg", "png", "bmp", "gif", "webp", "heic", "heif")
        private val AUDIO = setOf("wav", "mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "amr", "3ga")
        private val VIDEO = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi", "ts")
        const val PROBE_BYTES = 1024
        private const val FRAMES = 8
        private const val DIRECT_AUDIO_MS = 30_000L
        private const val MAX_SIDE = 1600
        private const val MAX_TEXT_BYTES = 500_000L
        private const val MAX_PREVIEW = 8_000

        fun kindOf(name: String, type: String, head: ByteArray): StagedAttachment.Kind {
            val extension = name.substringAfterLast('.', "").lowercase()
            return when {
                isText(head) || type.startsWith("image/svg") -> StagedAttachment.Kind.FILE
                type.startsWith("image/") || extension in IMAGES -> StagedAttachment.Kind.IMAGE
                type.startsWith("video/") || extension in VIDEO -> StagedAttachment.Kind.VIDEO
                type.startsWith("audio/") || extension in AUDIO -> StagedAttachment.Kind.AUDIO
                else -> StagedAttachment.Kind.FILE
            }
        }

        fun isText(head: ByteArray): Boolean {
            if (head.any { it == 0.toByte() }) return false
            val decoder = Charsets.UTF_8.newDecoder()
            return !decoder.decode(ByteBuffer.wrap(head), CharBuffer.allocate(head.size + 1), false).isError
        }

        fun isImage(path: String): Boolean = path.substringAfterLast('.').lowercase() in IMAGES

        fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
            var sample = 1
            while (maxOf(width, height) / (sample * 2) >= maxSide) sample *= 2
            return sample
        }
    }
}
