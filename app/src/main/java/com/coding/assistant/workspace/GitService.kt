package com.coding.assistant.workspace

import com.coding.assistant.SafeDelete
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ListBranchCommand
import org.eclipse.jgit.api.TransportCommand
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.EmptyProgressMonitor
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.submodule.SubmoduleStatusType
import org.eclipse.jgit.submodule.SubmoduleWalk
import org.eclipse.jgit.transport.PushResult
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.RemoteConfig
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilterGroup
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GitService(private val token: () -> String?) {
    private suspend fun <T> onRepo(dir: File, block: (Git) -> T): T = withContext(Dispatchers.IO) {
        val root = findRoot(dir) ?: throw IOException("${dir.path} is not inside a git repository")
        open(root).use { block(Git(it)) }
    }

    private fun open(root: File): Repository = FileRepositoryBuilder().setWorkTree(root).setup().build()

    fun findRoot(dir: File): File? = GitInfo.findRoot(dir)

    suspend fun init(dir: File): String = withContext(Dispatchers.IO) {
        if (File(dir, ".git").exists()) return@withContext "Already a git repository"
        Git.init().setDirectory(dir).setInitialBranch("main").call().close()
        "Initialised a git repository in ${dir.path}"
    }

    suspend fun status(dir: File): String = onRepo(dir) { git ->
        val status = git.status().call()
        buildString {
            appendLine("Branch: ${git.repository.branch ?: "(none)"}")
            section("Staged", status.added + status.changed + status.removed)
            section("Modified", status.modified)
            section("Deleted", status.missing)
            section("Untracked", status.untracked)
            section("Conflicts", status.conflicting)
            section("Submodules not fetched", missingSubmodules(git))
            if (status.isClean) appendLine("Working tree clean")
        }.trimEnd()
    }

    private fun StringBuilder.section(title: String, files: Set<String>) {
        if (files.isEmpty()) return
        appendLine("$title (${files.size}):")
        files.sorted().take(MAX_LISTED).forEach { appendLine("  $it") }
        if (files.size > MAX_LISTED) appendLine("  ... ${files.size - MAX_LISTED} more")
    }

    suspend fun diff(dir: File, path: String?, staged: Boolean): String = onRepo(dir) { git ->
        val out = ByteArrayOutputStream()
        val repo = git.repository
        DiffFormatter(out).use { formatter ->
            formatter.setRepository(repo)
            repoPath(git, dir, path)?.let { formatter.pathFilter = PathFilterGroup.createFromStrings(it) }
            val index = DirCacheIterator(repo.readDirCache())
            if (staged) formatter.format(headTree(repo), index) else formatter.format(index, FileTreeIterator(repo))
        }
        out.toString("UTF-8").ifBlank { "No ${if (staged) "staged" else "unstaged"} changes" }
    }

    private fun headTree(repo: Repository) = repo.resolve("HEAD^{tree}")?.let { tree ->
        CanonicalTreeParser().apply { repo.newObjectReader().use { reset(it, tree) } }
    } ?: EmptyTreeIterator()

    suspend fun log(dir: File, limit: Int): String = onRepo(dir) { git ->
        if (git.repository.resolve("HEAD") == null) return@onRepo "No commits yet"
        val dates = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        git.log().setMaxCount(limit.coerceIn(1, 50)).call().joinToString("\n") { commit ->
            "${commit.name.take(9)} ${dates.format(Date(commit.commitTime * 1000L))} " +
                "${commit.authorIdent.name}: ${commit.shortMessage}"
        }
    }

    suspend fun branches(dir: File): String = onRepo(dir) { git ->
        val current = git.repository.fullBranch
        git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call().joinToString("\n") { ref ->
            (if (ref.name == current) "* " else "  ") + Repository.shortenRefName(ref.name)
        }.ifBlank { "No branches yet" }
    }

    private fun missingSubmodules(git: Git): Set<String> = runCatching {
        git.submoduleStatus().call().values
            .filter { it.type == SubmoduleStatusType.MISSING || it.type == SubmoduleStatusType.UNINITIALIZED }
            .map { it.path }.toSet()
    }.getOrDefault(emptySet())

    suspend fun checkout(dir: File, branch: String, create: Boolean): String = onRepo(dir) { git ->
        if (create && git.repository.resolve(Constants.HEAD) == null) return@onRepo startOn(git.repository, branch)
        val remoteOnly = !create && git.repository.findRef("refs/heads/$branch") == null &&
            git.repository.findRef("refs/remotes/origin/$branch") != null
        val command = git.checkout().setName(branch).setCreateBranch(create || remoteOnly)
        if (remoteOnly) command.setStartPoint("origin/$branch")
        command.call()
        "On branch ${git.repository.branch}"
    }

    private fun startOn(repo: Repository, branch: String): String {
        val ref = Constants.R_HEADS + branch
        if (!Repository.isValidRefName(ref)) throw IOException("$branch is not a valid branch name")
        repo.updateRef(Constants.HEAD).link(ref)
        return "On branch ${repo.branch}"
    }

    private fun repoPath(git: Git, dir: File, path: String?): String? {
        val root = git.repository.workTree.canonicalFile
        val given = path?.trim().orEmpty()
        val inProject = if (given.startsWith("/")) File(given) else File(dir, given)
        val inRepo = File(root, given)
        val file = (if (!inProject.exists() && inRepo.exists()) inRepo else inProject).canonicalFile
        if (!file.startsWith(root)) throw IOException("$given is outside the repository")
        return file.relativeTo(root).path.ifEmpty { null }
    }

    suspend fun commit(dir: File, message: String, paths: List<String>): String = onRepo(dir) { git ->
        val targets = paths.ifEmpty { listOf("") }.mapNotNull { repoPath(git, dir, it) }
        stage(git, targets)
        val status = git.status().call()
        val staged = status.added + status.changed + status.removed
        val wanted = staged.filter { file -> targets.isEmpty() || targets.any { file == it || file.startsWith("$it/") } }
        if (wanted.isEmpty()) return@onRepo "Nothing to commit"
        val config = git.repository.config
        val ident = PersonIdent(
            config.getString("user", null, "name") ?: DEFAULT_NAME,
            config.getString("user", null, "email") ?: DEFAULT_EMAIL,
        )
        val commit = git.commit().setMessage(message).setAuthor(ident).setCommitter(ident).setSign(false)
            .also { if (wanted.size < staged.size) wanted.forEach(it::setOnly) }
            .call()
        "Committed ${commit.name.take(9)}: ${commit.shortMessage}"
    }

    private fun stage(git: Git, paths: List<String>) {
        val targets = paths.ifEmpty { listOf(".") }
        git.add().also { add -> targets.forEach(add::addFilepattern) }.call()
        git.add().setUpdate(true).also { add -> targets.forEach(add::addFilepattern) }.call()
    }

    private class StopWithJob(private val job: Job?, private val onTask: (String) -> Unit = {}) : EmptyProgressMonitor() {
        override fun beginTask(title: String?, totalWork: Int) = onTask(title.orEmpty())
        override fun isCancelled(): Boolean = job?.isActive == false
    }

    private suspend fun <T> onRemote(dir: File, block: (Git, StopWithJob) -> T): T {
        val monitor = StopWithJob(currentCoroutineContext()[Job])
        return try {
            onRepo(dir) { git -> block(git, monitor) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        }
    }

    suspend fun pull(dir: File): String = onRemote(dir) { git, monitor ->
        prepareRemote(git)
        val result = git.pull().setProgressMonitor(monitor).authenticated().call()
        val merge = result.mergeResult?.mergeStatus?.toString() ?: result.rebaseResult?.status?.toString().orEmpty()
        if (!result.isSuccessful) throw IOException("Pull stopped: $merge")
        "Pulled ${git.repository.branch}: $merge"
    }

    suspend fun push(dir: File): String = onRemote(dir) { git, monitor ->
        val branch = git.repository.branch ?: throw IOException("No branch is checked out")
        val url = pushTargets(git)
        val results = git.push().setRemote(ORIGIN).add("refs/heads/$branch").setProgressMonitor(monitor).authenticated().call()
        checkPush(results)
        "Pushed $branch to $url"
    }

    private fun checkPush(results: Iterable<PushResult>) {
        val failed = results.flatMap { it.remoteUpdates }.filter {
            it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE
        }
        if (failed.isNotEmpty()) {
            throw IOException("Push rejected: " + failed.joinToString { "${it.status} ${it.message.orEmpty()}".trim() })
        }
    }

    suspend fun pushUrl(dir: File): String = onRepo(dir, ::pushTargets)

    private fun pushTargets(git: Git): String =
        prepareRemote(git).let { it.pushURIs.ifEmpty { it.getURIs() } }.joinToString()

    private fun prepareRemote(git: Git): RemoteConfig {
        val config = git.repository.config
        val given = RemoteConfig(config, ORIGIN)
        if (given.getURIs().isEmpty()) throw IOException("No 'origin' remote is configured")
        for ((key, addresses) in listOf("url" to given.getURIs(), "pushurl" to given.pushURIs)) {
            val before = addresses.map { it.toPrivateString() }
            val after = before.map(GitHubAuth::transportUrl)
            if (after != before) config.setStringList("remote", ORIGIN, key, after)
        }
        val remote = RemoteConfig(config, ORIGIN)
        (remote.getURIs() + remote.pushURIs).firstOrNull { it.isRemote && (it.scheme == null || "ssh" in it.scheme) }
            ?.let { throw IOException("SSH remotes are not supported, use an https address: $it") }
        return remote
    }

    private fun <C : TransportCommand<C, *>> C.authenticated(): C {
        val secret = token()
        if (!secret.isNullOrBlank()) setCredentialsProvider(GitHubCredentials(secret))
        return setTimeout(NETWORK_TIMEOUT_SECONDS)
    }

    suspend fun clone(repoUrl: String, target: File, onProgress: (String) -> Unit = {}): Result<File> =
        withContext(Dispatchers.IO) {
            val existed = target.exists()
            if (existed && target.list()?.isNotEmpty() != false) {
                return@withContext Result.failure(IOException("${target.path} already exists and is not empty"))
            }
            val parent = target.absoluteFile.parentFile
                ?: return@withContext Result.failure(IOException("Invalid clone target"))
            val job = currentCoroutineContext()[Job]
            try {
                parent.mkdirs()
                Git.cloneRepository()
                    .setURI(repoUrl)
                    .setDirectory(target)
                    .setDepth(CLONE_DEPTH)
                    .authenticated()
                    .setProgressMonitor(StopWithJob(job, onProgress))
                    .call().use { fetchSubmodules(it, StopWithJob(job, onProgress)) }
                currentCoroutineContext()[Job]?.let { if (!it.isActive) throw CancellationException() }
                Result.success(target)
            } catch (e: Exception) {
                runCatching { if (target.exists()) SafeDelete.tree(target, parent) }
                if (e is CancellationException || job?.isActive == false) throw CancellationException("Clone cancelled")
                Result.failure(IOException(describe(e)))
            }
        }

    private fun fetchSubmodules(git: Git, monitor: StopWithJob, depth: Int = 0) {
        val paths = runCatching { git.submoduleInit().call() }.getOrDefault(emptyList())
        if (paths.isEmpty()) return
        val config = git.repository.config
        for (name in config.getSubsections("submodule")) {
            val url = GitHubAuth.transportUrl(config.getString("submodule", name, "url").orEmpty())
            if (url.startsWith("https://")) config.setString("submodule", name, "url", url)
            else config.unsetSection("submodule", name)
        }
        runCatching { config.save() }.onFailure { return }
        for (path in paths) {
            if (monitor.isCancelled) return
            runCatching {
                git.submoduleUpdate().addPath(path).setProgressMonitor(monitor).authenticated().call()
                if (depth < MAX_SUBMODULE_DEPTH) {
                    SubmoduleWalk.getSubmoduleRepository(git.repository, path)?.use { fetchSubmodules(Git(it), monitor, depth + 1) }
                }
            }
        }
    }

    private fun describe(error: Exception): String {
        val text = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.firstOrNull().orEmpty()
        val hint = if ("not authorized" in text || "Authentication is required" in text) {
            " (private repository? Add a GitHub token in the Workspace tab)"
        } else ""
        return redact(text) + hint
    }

    fun redact(text: String): String = token()?.takeIf { it.isNotBlank() }?.let { text.replace(it, "***") } ?: text

    private companion object {
        const val ORIGIN = "origin"
        const val MAX_SUBMODULE_DEPTH = 3
        const val MAX_LISTED = 60
        const val CLONE_DEPTH = 50
        const val NETWORK_TIMEOUT_SECONDS = 60
        const val DEFAULT_NAME = "VibeCoder"
        const val DEFAULT_EMAIL = "agent@vibecoder.local"
    }
}
