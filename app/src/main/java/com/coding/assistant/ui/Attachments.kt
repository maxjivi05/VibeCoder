package com.coding.assistant.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.coding.assistant.R
import java.io.File
import java.io.IOException

data class StagedAttachment(
    val path: String,
    val name: String,
    val kind: Kind,
    val textPreview: String? = null,
) {
    enum class Kind { IMAGE, AUDIO, FILE }
}

class AttachmentImporter(private val context: Context) {
    fun import(uri: Uri, filesTo: File): StagedAttachment {
        val name = displayName(uri)
        val extension = name.substringAfterLast('.', "").lowercase()
        val type = context.contentResolver.getType(uri).orEmpty()
        val media = File(context.filesDir, "attachments")
        return when {
            type.startsWith("image/") || extension in IMAGES -> {
                val target = unique(media, name.substringBeforeLast('.') + ".jpg")
                saveImage(uri, target)
                StagedAttachment(target.path, name, StagedAttachment.Kind.IMAGE)
            }
            extension in AUDIO -> StagedAttachment(copy(uri, unique(media, name)).path, name, StagedAttachment.Kind.AUDIO)
            type.startsWith("audio/") -> throw IOException(context.getString(R.string.audio_unsupported))
            else -> {
                val file = copy(uri, unique(File(filesTo, "imports"), name))
                StagedAttachment(file.path, name, StagedAttachment.Kind.FILE, preview(file))
            }
        }
    }

    private fun displayName(uri: Uri): String {
        val raw = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return raw.orEmpty().substringAfterLast('/').replace(Regex("[^\\w .()+-]"), "_").trim().trimStart('.')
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
        private val AUDIO = setOf("wav", "mp3", "flac")
        private const val MAX_SIDE = 1600
        private const val MAX_TEXT_BYTES = 500_000L
        private const val MAX_PREVIEW = 8_000

        fun isImage(path: String): Boolean = path.substringAfterLast('.').lowercase() in IMAGES

        fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
            var sample = 1
            while (maxOf(width, height) / (sample * 2) >= maxSide) sample *= 2
            return sample
        }
    }
}
