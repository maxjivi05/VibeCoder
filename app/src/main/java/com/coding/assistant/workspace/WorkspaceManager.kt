package com.coding.assistant.workspace

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
)

class WorkspaceManager(
    private val context: Context,
    private val shell: com.coding.assistant.agent.tools.SimpleShell,
) {

    data class WorkspaceState(
        val activeProject: WorkspaceProject? = null,
        val previousProjects: List<WorkspaceProject> = emptyList(),
        val isIndexing: Boolean = false,
        val lastError: String? = null,
    )

    private val _state = MutableStateFlow(WorkspaceState())
    val state: StateFlow<WorkspaceState> = _state

    private val fileIndexer = FileIndexer(context)
    private val gitAutomation = GitAutomation(shell)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private val workspacesFile: File get() = File(context.filesDir, "saved_workspaces.json")
    private val baseDirFile: File get() = File(context.filesDir, "workdir_base.txt")

    // ==================================================================
    // WORKING DIRECTORY — the base folder that holds all cloned/opened repos
    // ==================================================================

    /** The base working directory. Every cloned repo becomes a subfolder here. */
    fun getBaseDir(): File {
        val saved = try {
            if (baseDirFile.exists()) baseDirFile.readText().trim() else ""
        } catch (_: Exception) { "" }
        val dir = if (saved.isNotBlank()) File(saved) else File(context.filesDir, "projects")
        dir.mkdirs()
        return dir
    }

    /** Change the base working directory. Returns failure if it isn't usable. */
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
            Result.success(dir)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** List repositories (subfolders) inside the base working directory, git repos first. */
    fun listRepos(): List<SavedWorkspace> {
        val base = getBaseDir()
        val dirs = base.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.map { dir ->
            SavedWorkspace(
                name = dir.name,
                rootPath = dir.absolutePath,
                gitRemote = getGitRemoteForWorkspace(dir.absolutePath),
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
        list.removeAll { it.rootPath == workspace.rootPath }
        list.add(0, workspace)
        workspacesFile.writeText(json.encodeToString(list.take(50)))
    }

    private fun removeSavedWorkspace(rootPath: String) {
        val list = getSavedWorkspaces().toMutableList()
        if (list.removeAll { it.rootPath == rootPath }) {
            workspacesFile.writeText(json.encodeToString(list))
        }
    }

    /** Permanently delete a repo's folder from the working directory. */
    suspend fun deleteRepo(dir: File): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val base = getBaseDir()
            val target = dir.canonicalFile
            // Safety: only ever delete a direct-or-nested folder inside the working dir.
            if (target == base.canonicalFile || !target.absolutePath.startsWith(base.canonicalFile.absolutePath + "/")) {
                return@withContext Result.failure(
                    Exception("Refusing to delete outside the working directory: ${target.absolutePath}")
                )
            }
            if (target.exists() && !target.deleteRecursively()) {
                return@withContext Result.failure(Exception("Could not fully delete ${target.name}"))
            }
            removeSavedWorkspace(target.absolutePath)
            // If the deleted repo was the active project, clear the workspace.
            if (_state.value.activeProject?.rootPath == target.absolutePath) {
                _state.value = WorkspaceState()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun addDirectory(rootDir: File): Result<WorkspaceProject> {
        _state.value = _state.value.copy(isIndexing = true, lastError = null)

        return try {
            val result = fileIndexer.indexDirectory(rootDir)
            val previous = _state.value.activeProject

            shell.setWorkingDir(rootDir)
            _state.value = WorkspaceState(
                activeProject = result.project,
                previousProjects = listOfNotNull(previous),
                isIndexing = false,
            )

            saveWorkspace(SavedWorkspace(
                name = rootDir.name,
                rootPath = result.project.rootPath,
                gitRemote = getGitRemoteForWorkspace(result.project.rootPath),
            ))

            Result.success(result.project)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isIndexing = false,
                lastError = e.message,
            )
            Result.failure(e)
        }
    }

    suspend fun addDocumentTree(uri: Uri): Result<WorkspaceProject> {
        _state.value = _state.value.copy(isIndexing = true, lastError = null)

        return try {
            val result = fileIndexer.indexDocumentTree(uri)
            val previous = _state.value.activeProject

            _state.value = WorkspaceState(
                activeProject = result.project,
                previousProjects = listOfNotNull(previous),
                isIndexing = false,
            )

            saveWorkspace(SavedWorkspace(
                name = result.project.rootPath.substringAfterLast("/"),
                rootPath = result.project.rootPath,
                rootUri = uri.toString(),
            ))

            Result.success(result.project)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isIndexing = false,
                lastError = e.message,
            )
            Result.failure(e)
        }
    }

    /**
     * Re-open the most recently used workspace whose folder still exists.
     *
     * Without this the active project was null on every cold start: the workspace the user
     * had set up lived only in `saved_workspaces.json` until they manually re-picked it, so
     * the assistant was told "No active workspace" and would answer that no repository was
     * linked — which is exactly what it looked like from the chat side.
     */
    suspend fun restoreLastWorkspace(): Result<WorkspaceProject>? {
        if (_state.value.activeProject != null) return null
        val candidate = (getSavedWorkspaces() + listRepos())
            .distinctBy { it.rootPath }
            .sortedByDescending { it.lastOpenedMs }
            .firstOrNull { File(it.rootPath).isDirectory }
            ?: return null
        return openRepo(File(candidate.rootPath))
    }

    /** Current branch name from .git/HEAD, or "" when not a git repo / detached. */
    fun getGitBranchForWorkspace(rootPath: String): String = try {
        val head = File(File(rootPath, ".git"), "HEAD")
        if (!head.exists()) "" else {
            val text = head.readText().trim()
            if (text.startsWith("ref:")) text.substringAfterLast('/') else "(detached ${text.take(8)})"
        }
    } catch (_: Exception) { "" }

    /** "owner/repo" parsed out of an https or ssh GitHub remote, or "" if it isn't one. */
    fun getRepoSlug(remote: String): String = try {
        Regex("""[:/]([\w.-]+)/([\w.-]+?)(?:\.git)?/?$""").find(remote.trim())
            ?.let { "${it.groupValues[1]}/${it.groupValues[2]}" } ?: ""
    } catch (_: Exception) { "" }

    /**
     * The workspace description injected into the model's system prompt.
     *
     * Deliberately leads with repository IDENTITY (remote URL, owner/repo slug, branch) —
     * previously this emitted only a path plus a flat file list, so the model had no way to
     * answer "which repo is linked?" and would say none was. The file list is grouped by
     * directory and puts the files that identify a project first.
     */
    fun getProjectStructuralMap(): String {
        val project = _state.value.activeProject ?: return "No active workspace."
        val root = project.rootPath
        val remote = getGitRemoteForWorkspace(root)
        val slug = getRepoSlug(remote)
        val branch = getGitBranchForWorkspace(root)

        return buildString {
            appendLine("Project name: ${root.trimEnd('/').substringAfterLast('/')}")
            appendLine("Absolute path: $root")
            if (remote.isNotBlank()) {
                appendLine("Git remote (origin): $remote")
                if (slug.isNotBlank()) appendLine("GitHub repository: $slug")
                if (branch.isNotBlank()) appendLine("Current branch: $branch")
                appendLine("=> This IS the repository currently linked to this session.")
            } else if (File(root, ".git").exists()) {
                appendLine("Git: local repository with no 'origin' remote configured.")
                if (branch.isNotBlank()) appendLine("Current branch: $branch")
            } else {
                appendLine("Git: this folder is not a git repository.")
            }
            appendLine("Indexed files: ${project.fileCount}")
            if (project.languageBreakdown.isNotEmpty()) {
                val langs = project.languageBreakdown.entries
                    .sortedByDescending { it.value }.take(6)
                    .joinToString(", ") { "${it.key} (${it.value})" }
                appendLine("Languages: $langs")
            }
            appendLine()

            val relative = project.files
                .filterNot { it.isDirectory }
                .map { it.path.removePrefix(root).trimStart('/') }
                .filter { it.isNotBlank() }

            // Surface the files that tell you what a project actually is before the bulk.
            val markers = setOf(
                "readme.md", "readme", "package.json", "build.gradle", "build.gradle.kts",
                "settings.gradle.kts", "cargo.toml", "go.mod", "pyproject.toml",
                "requirements.txt", "dockerfile", "makefile", "cmakelists.txt",
                "androidmanifest.xml", "pom.xml", "composer.json", "gemfile",
            )
            val key = relative.filter { it.substringAfterLast('/').lowercase() in markers }
            if (key.isNotEmpty()) {
                appendLine("Key files: ${key.take(12).joinToString(", ")}")
                appendLine()
            }

            appendLine("File tree (${minOf(relative.size, MAX_TREE_FILES)} of ${relative.size} shown):")
            relative.take(MAX_TREE_FILES)
                .groupBy { it.substringBeforeLast('/', "") }
                .toSortedMap()
                .forEach { (dir, filesInDir) ->
                    appendLine("  ${if (dir.isEmpty()) "." else dir}/")
                    filesInDir.take(MAX_TREE_FILES_PER_DIR).forEach {
                        appendLine("    ${it.substringAfterLast('/')}")
                    }
                    if (filesInDir.size > MAX_TREE_FILES_PER_DIR) {
                        appendLine("    … ${filesInDir.size - MAX_TREE_FILES_PER_DIR} more")
                    }
                }
        }
    }

    private companion object {
        const val MAX_TREE_FILES = 200
        const val MAX_TREE_FILES_PER_DIR = 25
    }

    fun getGitAutomation(): GitAutomation = gitAutomation

    fun getGitRemoteForWorkspace(rootPath: String): String {
        try {
            val gitDir = File(rootPath, ".git")
            if (!gitDir.exists()) return ""
            val configFile = File(gitDir, "config")
            if (!configFile.exists()) return ""
            val text = configFile.readText()
            val remoteMatch = Regex("""\[remote "origin"][\s\S]*?url\s*=\s*(.+)""").find(text)
            return remoteMatch?.groupValues?.getOrNull(1)?.trim() ?: ""
        } catch (_: Exception) { return "" }
    }

    suspend fun cloneGitHubRepo(repoUrl: String): Result<WorkspaceProject> = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(isIndexing = true, lastError = null)

        try {
            val repoName = repoUrl.trimEnd('/').substringAfterLast("/").removeSuffix(".git")
                .ifBlank { "repo" }
            // Organize under the base working directory: <baseDir>/<repoName>
            val base = getBaseDir()
            val cloneDir = File(base, repoName)

            // Already cloned? Just open it instead of re-downloading.
            if (File(cloneDir, ".git").exists()) {
                return@withContext openRepo(cloneDir)
            }

            val app = context as? com.coding.assistant.MainApplication
            val token = app?.gitCredentialManager?.getGitHubToken()

            // Clone with JGit (pure Java) — no native git binary, no child-process exec,
            // so it is immune to Android's app-storage execute restrictions.
            val cloneResult = RepoCloner.clone(repoUrl, cloneDir, token)

            if (cloneResult.isFailure) {
                val raw = cloneResult.exceptionOrNull()?.message ?: "unknown error"
                val safe = raw.replace(token ?: " nomatch", "***")
                val err = "Clone failed: $safe"
                _state.value = _state.value.copy(isIndexing = false, lastError = err)
                return@withContext Result.failure(Exception(err))
            }

            saveWorkspace(SavedWorkspace(
                name = repoName,
                rootPath = cloneDir.absolutePath,
                gitRemote = repoUrl,
            ))
            openRepo(cloneDir)
        } catch (e: Exception) {
            _state.value = _state.value.copy(isIndexing = false, lastError = e.message)
            Result.failure(e)
        }
    }

    /** Open a repo/folder as the active workspace and point the shell's cwd at it. */
    suspend fun openRepo(dir: File): Result<WorkspaceProject> = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(isIndexing = true, lastError = null)
        try {
            val result = fileIndexer.indexDirectory(dir)
            val previous = _state.value.activeProject
            shell.setWorkingDir(dir)
            _state.value = WorkspaceState(
                activeProject = result.project,
                previousProjects = listOfNotNull(previous),
                isIndexing = false,
            )
            saveWorkspace(SavedWorkspace(
                name = dir.name,
                rootPath = dir.absolutePath,
                gitRemote = getGitRemoteForWorkspace(dir.absolutePath),
            ))
            Result.success(result.project)
        } catch (e: Exception) {
            _state.value = _state.value.copy(isIndexing = false, lastError = e.message)
            Result.failure(e)
        }
    }

    fun clearWorkspace() {
        _state.value = WorkspaceState()
    }
}
