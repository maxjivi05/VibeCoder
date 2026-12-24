package com.coding.assistant.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.coding.assistant.SafeDelete
import com.coding.assistant.agent.tools.SimpleShell
import com.coding.assistant.ai.SystemPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SavedWorkspace(
    val name: String,
    val rootPath: String,
    val rootUri: String = "",
    val gitRemote: String = "",
    val lastOpenedMs: Long = System.currentTimeMillis(),
) {
    val key: String get() = rootUri.ifBlank { rootPath }
}

class WorkspaceManager(
    private val context: Context,
    private val shell: SimpleShell,
    private val git: GitService,
) {
    data class WorkspaceState(
        val baseDir: File,
        val activeProject: WorkspaceProject? = null,
        val isIndexing: Boolean = false,
        val progress: String = "",
        val lastError: String? = null,
    )

    private val _state = MutableStateFlow(WorkspaceState(getBaseDir()))
    val state: StateFlow<WorkspaceState> = _state

    private val fileIndexer = FileIndexer(context)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private val workspacesFile: File get() = File(context.filesDir, "saved_workspaces.json")
    private val baseDirFile: File get() = File(context.filesDir, "workdir_base.txt")

    fun getBaseDir(): File {
        val saved = try {
            if (baseDirFile.exists()) baseDirFile.readText().trim() else ""
        } catch (_: Exception) { "" }
        val chosen = saved.takeIf { it.isNotBlank() }?.let(::File)
        if (chosen != null && (chosen.isDirectory || chosen.mkdirs())) return chosen
        return File(context.filesDir, "projects").also { it.mkdirs() }
    }

    fun setBaseDir(path: String): Result<File> {
        val dir = File(path.trim())
        return try {
            if (!dir.exists() && !dir.mkdirs()) {
                return Result.failure(Exception("Cannot create directory: $path"))
            }
            if (!dir.isDirectory || !dir.canWrite()) {
                return Result.failure(Exception("Not a writable directory: $path"))
            }
            baseDirFile.writeText(dir.absolutePath)
            if (_state.value.activeProject == null) shell.setWorkingDir(dir)
            _state.update { it.copy(baseDir = dir) }
            Result.success(dir)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun listRepos(): List<SavedWorkspace> {
        val base = getBaseDir()
        val dirs = base.listFiles()?.filter { it.isDirectory && (it.name != StoragePaths.IMPORTS || GitInfo.isGitRepo(it.path)) } ?: return emptyList()
        return dirs.map { dir ->
            SavedWorkspace(
                name = dir.name,
                rootPath = dir.absolutePath,
                gitRemote = GitInfo.remoteOf(dir.absolutePath),
                lastOpenedMs = dir.lastModified(),
            )
        }.sortedWith(compareByDescending<SavedWorkspace> { it.gitRemote.isNotBlank() }
            .thenByDescending { it.lastOpenedMs })
    }

    fun getSavedWorkspaces(): List<SavedWorkspace> {
        return try {
            if (!workspacesFile.exists()) return emptyList()
            val text = workspacesFile.readText()
            if (text.isBlank()) return emptyList()
            json.decodeFromString<List<SavedWorkspace>>(text)
        } catch (_: Exception) { emptyList() }
    }

    private fun saveWorkspace(workspace: SavedWorkspace) {
        val list = getSavedWorkspaces().toMutableList()
        list.removeAll { it.key == workspace.key }
        list.add(0, workspace)
        workspacesFile.writeText(json.encodeToString(list.take(50)))
    }

    private fun removeSavedWorkspace(rootPath: String) {
        val list = getSavedWorkspaces().toMutableList()
        if (list.removeAll { it.rootPath == rootPath }) {
            workspacesFile.writeText(json.encodeToString(list))
        }
    }

    private fun isSameFolder(path: String, folder: File): Boolean =
        path.startsWith("/") && runCatching { File(path).canonicalFile == folder }.getOrDefault(false)

    suspend fun deleteRepo(dir: File): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val base = getBaseDir()
            val target = dir.canonicalFile
            if (target == base.canonicalFile || !target.absolutePath.startsWith(base.canonicalFile.absolutePath + "/")) {
                return@withContext Result.failure(
                    Exception("Refusing to delete outside the working directory: ${target.absolutePath}")
                )
            }
            if (dir.exists()) SafeDelete.tree(dir, base)
            getSavedWorkspaces().map { it.rootPath }.filter { isSameFolder(it, target) }.forEach(::removeSavedWorkspace)
            if (_state.value.activeProject?.rootPath?.let { isSameFolder(it, target) } == true) {
                clearWorkspace()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun open(index: suspend () -> WorkspaceProject): Result<WorkspaceProject> {
        _state.update { it.copy(isIndexing = true, lastError = null) }
        return try {
            val project = index()
            val dir = File(project.rootPath).takeIf { project.rootUri == null }
            shell.setWorkingDir(dir ?: getBaseDir())
            saveWorkspace(
                SavedWorkspace(
                    name = project.rootPath.substringAfterLast('/'),
                    rootPath = project.rootPath,
                    rootUri = project.rootUri?.toString().orEmpty(),
                    gitRemote = dir?.let { GitInfo.remoteOf(it.path) }.orEmpty(),
                ),
            )
            _state.update { WorkspaceState(it.baseDir, project) }
            Result.success(project)
        } catch (e: CancellationException) {
            _state.update { it.copy(isIndexing = false, progress = "") }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(isIndexing = false, progress = "", lastError = e.message) }
            Result.failure(e)
        }
    }

    suspend fun openRepo(dir: File): Result<WorkspaceProject> = open { fileIndexer.indexDirectory(dir) }

    suspend fun createProject(name: String): Result<WorkspaceProject> {
        val clean = name.trim().replace(Regex("[^\\w.-]+"), "-").trim('-', '.')
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Invalid name"))
        val dir = File(getBaseDir(), clean)
        if (dir.exists()) return Result.failure(IllegalArgumentException("$clean already exists"))
        return open {
            if (!dir.mkdirs()) throw java.io.IOException("Cannot create ${dir.path}")
            git.init(dir)
            fileIndexer.indexDirectory(dir)
        }
    }

    suspend fun openDocumentTree(uri: Uri): Result<WorkspaceProject> {
        val dir = StoragePaths.fromTreeUri(uri)?.let(::File)
        if (dir != null && dir.canRead() && dir.list() != null) return openRepo(dir)
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        return open { fileIndexer.indexDocumentTree(uri) }
    }

    suspend fun reopen(workspace: SavedWorkspace): Result<WorkspaceProject> =
        if (workspace.rootUri.isNotBlank()) openDocumentTree(Uri.parse(workspace.rootUri))
        else openRepo(File(workspace.rootPath))

    fun activeKey(): String = _state.value.activeProject?.key.orEmpty()

    fun activeName(): String = _state.value.activeProject?.rootPath?.trimEnd('/')?.substringAfterLast('/').orEmpty()

    suspend fun openKey(key: String): Boolean = when {
        key.isBlank() -> true.also { clearWorkspace() }
        key.startsWith("content://") -> openDocumentTree(Uri.parse(key)).isSuccess
        File(key).isDirectory -> openRepo(File(key)).isSuccess
        else -> false
    }.also { opened -> if (!opened) clearWorkspace() }

    suspend fun refresh() {
        val project = _state.value.activeProject ?: return
        val fresh = runCatching {
            if (project.rootUri != null) fileIndexer.indexDocumentTree(project.rootUri)
            else fileIndexer.indexDirectory(File(project.rootPath))
        }.getOrNull() ?: return
        _state.update { if (it.activeProject?.key == project.key) it.copy(activeProject = fresh) else it }
    }

    suspend fun restoreLastWorkspace() {
        if (_state.value.activeProject != null) return
        val candidate = getSavedWorkspaces().firstOrNull { it.rootUri.isNotBlank() || File(it.rootPath).isDirectory }
            ?: listRepos().maxByOrNull { it.lastOpenedMs }
            ?: return
        reopen(candidate)
    }

    fun describeProject(maxChars: Int): String {
        val project = _state.value.activeProject ?: return SystemPrompt.NO_WORKSPACE
        val root = project.rootPath
        val remote = GitInfo.remoteOf(root)
        val branch = GitInfo.branchOf(root)
        val room = maxChars.coerceAtLeast(MIN_CONTEXT_CHARS)
        return buildString {
            appendLine("Project name: ${root.trimEnd('/').substringAfterLast('/')}")
            if (project.rootUri == null) appendLine("Absolute path: $root")
            else appendLine("Opened through the system file picker: use relative paths; shell and git cannot reach it.")
            when {
                remote.isNotBlank() -> {
                    appendLine("Git remote (origin): $remote")
                    GitInfo.slugOf(remote).takeIf { it.isNotBlank() }?.let { appendLine("GitHub repository: $it") }
                }
                GitInfo.isGitRepo(root) -> appendLine("Git: local repository without an 'origin' remote")
                project.rootUri == null -> appendLine("Git: this folder is not a git repository")
            }
            if (branch.isNotBlank()) appendLine("Current branch: $branch")
            val languages = project.languageBreakdown.entries.sortedByDescending { it.value }.take(5)
            if (languages.isNotEmpty()) {
                appendLine("Languages: " + languages.joinToString { "${FileIndexer.languageName(it.key)} (${it.value})" })
            }
            append(instructionFiles(root, room / 2))
            append(fileTree(project, room - length))
        }
    }

    private fun fileTree(project: WorkspaceProject, room: Int): String {
        val relative = project.files.filterNot { it.isDirectory }
            .map { it.path.removePrefix(project.rootPath).trimStart('/') }
        val (assets, listed) = relative.partition(FileIndexer::isAsset)
        val out = StringBuilder()
        val key = relative.filter { it.substringAfterLast('/').lowercase() in KEY_FILES }.sortedBy { it.count { c -> c == '/' } }
        if (key.isNotEmpty()) out.appendLine("Key files: ${key.take(10).joinToString(", ")}")
        out.appendLine("Files (${relative.size}):")
        if (assets.isNotEmpty()) {
            val kinds = assets.groupingBy { it.substringAfterLast('.').lowercase() }.eachCount().entries.sortedByDescending { it.value }
            out.appendLine("Not listed below: " + kinds.take(MAX_ASSET_KINDS).joinToString { "${it.value} .${it.key}" })
        }
        val folders = listed.groupBy { it.substringBeforeLast('/', "") }.toSortedMap(compareBy({ it.count { c -> c == '/' } }, { it }))
        for ((folder, files) in folders) {
            val names = files.take(MAX_TREE_FILES_PER_DIR).joinToString(", ") { it.substringAfterLast('/') }
            val more = if (files.size > MAX_TREE_FILES_PER_DIR) ", +${files.size - MAX_TREE_FILES_PER_DIR}" else ""
            val line = "  ${folder.ifEmpty { "." }}/: $names$more"
            if (out.length + line.length > room) {
                out.appendLine("  ... more folders not listed; use search_workspace")
                break
            }
            out.appendLine(line)
        }
        return out.toString()
    }

    private fun instructionFiles(root: String, maxChars: Int): String {
        val file = INSTRUCTION_FILES.map { File(root, it) }.firstOrNull { it.isFile } ?: return ""
        val text = runCatching { file.bufferedReader().use { r -> CharArray(maxChars).let { String(it, 0, maxOf(0, r.read(it))) } } }
            .getOrDefault("")
        return if (text.isBlank()) "" else "Project instructions from ${file.name}:\n${text.trim()}\n"
    }

    suspend fun cloneRepository(input: String): Result<WorkspaceProject> = withContext(Dispatchers.IO) {
        val url = GitHubAuth.normalizeRepoUrl(input)
            ?: return@withContext Result.failure(IllegalArgumentException("Not a repository address: ${input.trim()}"))
        val base = getBaseDir()
        val target = File(base, GitHubAuth.repoName(url))
        if (File(target, ".git").exists() && GitInfo.slugOf(GitInfo.remoteOf(target.path)) == GitInfo.slugOf(url)) {
            return@withContext openRepo(target)
        }
        _state.update { it.copy(isIndexing = true, lastError = null, progress = "") }
        try {
            git.clone(url, target) { step -> _state.update { it.copy(progress = step) } }.getOrThrow()
            openRepo(target)
        } catch (e: CancellationException) {
            _state.update { it.copy(isIndexing = false, progress = "") }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(isIndexing = false, progress = "", lastError = e.message) }
            Result.failure(e)
        }
    }

    fun clearWorkspace() {
        val base = getBaseDir()
        shell.setWorkingDir(base)
        _state.value = WorkspaceState(base)
    }

    private companion object {
        const val MAX_TREE_FILES_PER_DIR = 25
        const val MAX_ASSET_KINDS = 6
        const val MIN_CONTEXT_CHARS = 1_200
        val INSTRUCTION_FILES = listOf("AGENTS.md", "CLAUDE.md", ".cursorrules", "CONTRIBUTING.md")
        val KEY_FILES = setOf(
            "readme.md", "readme", "package.json", "build.gradle", "build.gradle.kts",
            "settings.gradle.kts", "cargo.toml", "go.mod", "pyproject.toml",
            "requirements.txt", "dockerfile", "makefile", "cmakelists.txt",
            "androidmanifest.xml", "pom.xml", "composer.json", "gemfile",
        )
    }
}
