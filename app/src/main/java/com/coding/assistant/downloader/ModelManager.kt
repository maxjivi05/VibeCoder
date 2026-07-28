package com.coding.assistant.downloader

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class ImportState(
    val isImporting: Boolean = false,
    val fileName: String = "",
    val progress: Float = 0f,
    val statusText: String = "",
    val error: String? = null,
    val success: Boolean = false,
)

class ModelManager(private val context: Context) {

    val modelsDir: File get() = File(context.filesDir, "models")

    private val _importState = MutableStateFlow(ImportState())
    val importState: StateFlow<ImportState> = _importState

    // ---- Selected model (the one the engine loads) — persisted across launches ----
    private val prefs = context.getSharedPreferences("model_prefs", Context.MODE_PRIVATE)
    private val _selectedModel = MutableStateFlow(loadSelectedModel())
    val selectedModel: StateFlow<CatalogModel> = _selectedModel

    private fun loadSelectedModel(): CatalogModel {
        val id = prefs.getString("selected_model_id", null)
        return ModelCatalog.models.firstOrNull { it.id == id } ?: ModelCatalog.defaultModel
    }

    /** Persist [model] as the model the engine should load, and emit the change. */
    fun selectModel(model: CatalogModel) {
        prefs.edit().putString("selected_model_id", model.id).apply()
        _selectedModel.value = model
    }

    fun currentSelected(): CatalogModel = _selectedModel.value

    /** Absolute path where the selected model's GGUF lives (whether present or not). */
    fun selectedModelPath(): String = getModelFile(currentSelected().fileName).absolutePath

    fun isSelectedDownloaded(): Boolean = isModelDownloaded(currentSelected().fileName)

    init {
        modelsDir.mkdirs()
    }

    fun getModelFile(fileName: String): File = File(modelsDir, fileName)

    // ---- Multimodal projector (mmproj) — required for image/audio analysis ----

    /** Path to a model's vision/audio projector next to its .gguf, or null if text-only. */
    fun mmprojPath(model: CatalogModel): String? =
        model.mmprojFile?.let { getModelFile(it).absolutePath }

    /** True if [model] is multimodal but its projector file isn't downloaded (or is empty). */
    fun mmprojMissing(model: CatalogModel): Boolean {
        val f = model.mmprojFile?.let { getModelFile(it) } ?: return false  // text-only
        return !(f.exists() && f.length() > 0)
    }

    /**
     * Guarantee a multimodal model's projector is present so image/audio analysis actually
     * works (without it the model can't see attachments and would hallucinate a description).
     * If [model] declares an mmproj that's missing, start a background download of it. No-op
     * for text-only models or when the projector is already there. Returns true if a fetch
     * was started. Safe to call repeatedly — the download service skips already-present files.
     */
    fun ensureMmproj(model: CatalogModel): Boolean {
        val repo = model.mmprojRepo ?: return false
        val file = model.mmprojFile ?: return false
        if (!isModelDownloaded(model.fileName)) return false  // wait for the base model first
        if (!mmprojMissing(model)) return false
        ModelDownloadService.startDownload(context, repo, file)
        return true
    }

    fun isModelDownloaded(fileName: String): Boolean {
        val file = getModelFile(fileName)
        return file.exists() && file.length() > 0
    }

    /**
     * Whether the model the engine is set to load is on disk, together with its projector
     * if it has one. This used to answer for a hardcoded LiteRT-LM artifact the engine
     * can't even open, so it was independent of what the user had actually selected.
     */
    fun selectedModelReady(): Boolean {
        val m = _selectedModel.value
        if (!isModelDownloaded(m.fileName)) return false
        val mmproj = m.mmprojFile ?: return true
        return isModelDownloaded(mmproj)
    }

    fun getModelSize(fileName: String): Long = getModelFile(fileName).length()

    fun deleteModel(fileName: String): Boolean {
        val file = getModelFile(fileName)
        return if (file.exists()) file.delete() else false
    }

    /** Delete every downloaded model file (any catalog artifact present on disk). */
    fun deleteAllModels(): Int =
        modelsDir.listFiles()?.count { it.isFile && it.delete() } ?: 0

    suspend fun importModel(uri: Uri, expectedSha256: String? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            val fileName = uri.lastPathSegment ?: "imported_model.tflite"
            val targetFile = getModelFile(fileName)

            _importState.value = ImportState(
                isImporting = true,
                fileName = fileName,
                statusText = "Importing $fileName...",
            )

            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        val totalBytes = input.available().toLong()
                        var written = 0L
                        var bytesRead: Int

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            written += bytesRead
                            val progress = if (totalBytes > 0)
                                written.toFloat() / totalBytes
                            else 0f
                            _importState.value = _importState.value.copy(progress = progress)
                        }
                    }
                } ?: return@withContext Result.failure(IllegalStateException("Cannot open URI"))

                if (expectedSha256 != null) {
                    _importState.value = _importState.value.copy(
                        statusText = "Verifying $fileName...",
                    )
                    val actual = sha256(targetFile)
                    if (!actual.equals(expectedSha256, ignoreCase = true)) {
                        targetFile.delete()
                        _importState.value = ImportState(
                            error = "SHA-256 mismatch for $fileName",
                            statusText = "Verification failed",
                        )
                        return@withContext Result.failure(
                            SecurityException("SHA-256 mismatch")
                        )
                    }
                }

                _importState.value = ImportState(
                    success = true,
                    fileName = fileName,
                    statusText = "Imported $fileName",
                )
                Result.success(Unit)
            } catch (e: Exception) {
                targetFile.delete()
                _importState.value = ImportState(
                    error = "Import failed: ${e.message}",
                    statusText = "Error importing $fileName",
                )
                Result.failure(e)
            }
        }

    fun resetImportState() {
        _importState.value = ImportState()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
