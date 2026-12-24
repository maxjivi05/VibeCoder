package com.coding.assistant.downloader

import com.coding.assistant.media.MediaCatalog
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.coding.assistant.R
import com.coding.assistant.ai.GgufMetadata
import com.coding.assistant.net.Web
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException

data class ImportState(
    val isImporting: Boolean = false,
    val fileName: String = "",
    val progress: Float = 0f,
    val error: String? = null,
)

class ModelManager(
    private val context: Context,
    private val finder: ModelFinder,
    private val factFinder: ModelFactFinder,
    private val chip: () -> Chip,
) {
    val modelsDir: File = File(context.filesDir, "models").apply {
        mkdirs()
        listFiles { file -> file.isFile && file.name.endsWith(".import") }?.forEach { it.delete() }
    }

    private val _importState = MutableStateFlow(ImportState())
    val importState: StateFlow<ImportState> = _importState

    private val prefs = context.getSharedPreferences("model_prefs", Context.MODE_PRIVATE)
    private val cacheFile = File(context.filesDir, "model_catalog.json")
    private val _catalog = MutableStateFlow(loadCatalog())
    val catalog: StateFlow<Catalog> = _catalog
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val _imported = MutableStateFlow(scanImported())
    val imported: StateFlow<List<CatalogModel>> = _imported

    private val _selectedModel = MutableStateFlow(loadSelectedModel())
    val selectedModel: StateFlow<CatalogModel> = _selectedModel

    private fun catalogFiles(): Set<String> = _catalog.value.models.flatMap { listOfNotNull(it.fileName, it.mmprojFile) }.toSet()

    private fun scanImported(): List<CatalogModel> {
        val known = catalogFiles()
        return modelsDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("gguf", true) && it.name !in known && it.name !in MediaCatalog.fileNames && !ModelCatalog.isProjector(it.name) }
            .sortedBy { it.name.lowercase() }
            .map { file ->
                val projector = getModelFile(ModelCatalog.projectorName(file.name)).takeIf { it.isFile }
                CatalogModel(
                    id = "local:${file.name}", name = file.nameWithoutExtension, family = "", description = "",
                    hfRepo = "", fileName = file.name, parameterCount = "", quantization = "",
                    fileSizeBytes = file.length(), minRamMb = 0, license = "",
                    mmprojFile = projector?.name, mmprojSizeBytes = projector?.length() ?: 0L,
                )
            }
    }

    private fun loadSelectedModel(): CatalogModel {
        val id = prefs.getString("selected_model_id", null)
        val all = _catalog.value.models + _imported.value
        return all.firstOrNull { it.id == id } ?: all.firstOrNull { isModelDownloaded(it.fileName) } ?: recommended()
    }

    fun recommended(): CatalogModel = ModelRanking.best(_catalog.value.models, chip(), _catalog.value.facts)

    private fun loadCatalog(): Catalog {
        val saved = runCatching { Web.json.decodeFromString<Catalog>(cacheFile.readText()) }.getOrNull() ?: Catalog()
        return saved.copy(models = ModelRanking.merge(ModelCatalog.models, saved.models))
    }

    suspend fun scanForModels(force: Boolean) {
        if (!_scanning.compareAndSet(false, true)) return
        try {
            if (force || isStale(_catalog.value.scannedAt)) refreshModels()
            if (force || isStale(_catalog.value.factsAt)) refreshFacts()
        } finally {
            _scanning.value = false
        }
    }

    private fun isStale(time: Long) = System.currentTimeMillis() - time !in 0..SCAN_INTERVAL_MS

    private suspend fun refreshFacts() {
        val found = factFinder.find(_catalog.value.models)
        if (found.isEmpty()) return
        val ids = _catalog.value.models.map { it.id }.toSet()
        publish(_catalog.value.copy(facts = _catalog.value.facts.filterKeys { it in ids } + found, factsAt = System.currentTimeMillis()))
    }

    private suspend fun publish(next: Catalog) {
        withContext(Dispatchers.IO) { cacheFile.writeText(Web.json.encodeToString(next)) }
        _catalog.value = next
    }

    private suspend fun refreshModels() {
        try {
            val found = finder.find(chip())
            val kept = _catalog.value.models.filter { it.id == _selectedModel.value.id || isModelDownloaded(it.fileName) }
            val next = Catalog(
                ModelRanking.merge(ModelCatalog.models, kept + found.models), System.currentTimeMillis(), found.unsupported,
                facts = _catalog.value.facts, factsAt = _catalog.value.factsAt,
            )
            publish(next)
            if (!prefs.contains("selected_model_id")) _selectedModel.value = loadSelectedModel()
        } catch (e: IOException) {
            _catalog.value = _catalog.value.copy(error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun selectModel(model: CatalogModel) {
        prefs.edit().putString("selected_model_id", model.id).apply()
        _selectedModel.value = model
    }

    fun modelFor(path: String): CatalogModel? =
        File(path).name.let { name -> (_catalog.value.models + _imported.value).firstOrNull { it.fileName == name } }

    fun loadable(): CatalogModel? =
        (listOf(_selectedModel.value) + _imported.value + _catalog.value.models).firstOrNull { isModelDownloaded(it.fileName) }

    fun hasPartialFiles(model: CatalogModel): Boolean =
        listOfNotNull(model.fileName, model.mmprojFile).any { getModelFile("$it.part").isFile }

    fun currentSelected(): CatalogModel = _selectedModel.value

    fun selectedModelPath(): String = getModelFile(currentSelected().fileName).absolutePath

    fun getModelFile(fileName: String): File = File(modelsDir, fileName)

    fun projectorFor(modelPath: String): File? =
        modelFor(modelPath)?.mmprojFile?.let(::getModelFile)?.takeIf { it.isFile }

    fun hears(modelPath: String): Boolean =
        projectorFor(modelPath) != null && modelFor(modelPath)?.let { _catalog.value.facts[it.id]?.hearsAudio } == true

    fun isModelDownloaded(fileName: String): Boolean = getModelFile(fileName).let { it.isFile && it.length() > 0 }

    fun missingFiles(model: CatalogModel): List<String> =
        if (model.imported) emptyList()
        else listOfNotNull(model.fileName, model.mmprojFile).filterNot(::isModelDownloaded)

    fun download(model: CatalogModel) {
        val missing = missingFiles(model)
        if (missing.isEmpty()) return
        val sources = missing.associateWith { if (it == model.mmprojFile) model.mmprojSource ?: it else it }
        ModelDownloadService.startDownload(context, model.hfRepo, sources)
    }

    fun deleteModel(model: CatalogModel) {
        for (name in listOfNotNull(model.fileName, model.mmprojFile)) {
            getModelFile(name).delete()
            getModelFile("$name.part").delete()
        }
        _imported.value = scanImported()
        if (model.imported && currentSelected().id == model.id) {
            prefs.edit().remove("selected_model_id").apply()
            _selectedModel.value = loadSelectedModel()
        }
    }

    suspend fun importModel(uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        var part: File? = null
        try {
            val (name, size) = describe(uri)
            _importState.value = ImportState(isImporting = true, fileName = name)
            val target = getModelFile(savedName(name))
            if (target.exists()) throw IOException(context.getString(R.string.import_exists, name))
            if (size > modelsDir.usableSpace) throw IOException(context.getString(R.string.not_enough_storage))
            val temp = getModelFile("${target.name}.import").also { part = it }
            copy(uri, temp, size)
            if (!GgufMetadata.isGguf(temp)) throw IOException(context.getString(R.string.import_not_gguf))
            if (!temp.renameTo(target)) throw IOException(context.getString(R.string.import_failed_save))
            _imported.value = scanImported()
            _imported.value.firstOrNull { it.id == currentSelected().id }?.let { _selectedModel.value = it }
            _importState.value = ImportState()
            Result.success(Unit)
        } catch (e: CancellationException) {
            part?.delete()
            _importState.value = ImportState()
            throw e
        } catch (e: Exception) {
            part?.delete()
            _importState.value = ImportState(error = e.message ?: e.javaClass.simpleName)
            Result.failure(e)
        }
    }

    private fun savedName(name: String): String {
        if (!ModelCatalog.isProjector(name) || name in catalogFiles()) return name
        val owner = _imported.value.firstOrNull { it.id == currentSelected().id } ?: _imported.value.singleOrNull()
            ?: throw IOException(context.getString(R.string.import_projector_owner))
        return ModelCatalog.projectorName(owner.fileName)
    }

    private fun describe(uri: Uri): Pair<String, Long> {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val found = context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() to (if (cursor.isNull(1)) 0L else cursor.getLong(1)) else null
        }
        val raw = found?.first.orEmpty().substringAfterLast('/').replace(Regex("[^\\w.+-]"), "_").trimStart('.')
        val name = raw.ifEmpty { "model.gguf" }.let { if (it.endsWith(".gguf", true)) it else "$it.gguf" }
        return name to (found?.second ?: 0L)
    }

    private suspend fun copy(uri: Uri, target: File, size: Long) = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException(context.getString(R.string.import_cannot_open))
        input.use { source ->
            target.outputStream().use { output ->
                val buffer = ByteArray(1024 * 1024)
                var written = 0L
                while (true) {
                    ensureActive()
                    val n = source.read(buffer)
                    if (n == -1) break
                    output.write(buffer, 0, n)
                    written += n
                    if (size > 0) _importState.value = _importState.value.copy(progress = written.toFloat() / size)
                }
            }
        }
    }

    fun dismissImportError() {
        _importState.value = ImportState()
    }

    private companion object {
        const val SCAN_INTERVAL_MS = 12 * 60 * 60 * 1000L
    }
}
