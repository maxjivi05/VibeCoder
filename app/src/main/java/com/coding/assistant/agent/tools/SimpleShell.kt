package com.coding.assistant.agent.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class SimpleShell(
    private val homeDir: File,
    private val stateDir: File,
    private val shellPath: String = "/system/bin/sh",
    private val packages: PackageBackend? = null,
) {
    interface PackageBackend {
        fun environment(): Map<String, String>
        fun binPaths(): List<String>
        fun prelude(): String
        suspend fun run(words: List<String>): ShellResult
    }

    data class ShellResult(val exitCode: Int, val output: String)

    data class ShellLogEntry(
        val cwd: String,
        val command: String,
        val output: String,
        val exitCode: Int,
        val seq: Long,
        val sessionId: String,
    )

    @Volatile
    var sessionTag: String = ""

    @Volatile
    private var currentDir: File = homeDir

    @Volatile
    private var baseDir: File = homeDir

    @Volatile
    private var envOverrides: Map<String, String> = emptyMap()

    @Volatile
    private var secrets: List<String> = emptyList()

    @Volatile
    private var running: Running? = null

    private val runMutex = Mutex()
    private val sequence = AtomicLong()

    private val _log = MutableStateFlow<List<ShellLogEntry>>(emptyList())
    val log: StateFlow<List<ShellLogEntry>> = _log

    private val _liveOutput = MutableStateFlow("")
    val liveOutput: StateFlow<String> = _liveOutput

    private class Running(val process: Process, val pidFile: File, val shellPath: String) {
        fun kill() {
            val pid = runCatching { pidFile.readText().trim().toInt() }.getOrNull()
            if (pid != null && pid > 1) {
                runCatching {
                    ProcessBuilder(shellPath, "-c", "kill -9 -$pid 2>/dev/null || kill -9 $pid")
                        .redirectErrorStream(true).start().waitFor(2, TimeUnit.SECONDS)
                }
            }
            process.destroyForcibly()
        }
    }

    fun setEnvOverrides(env: Map<String, String>) {
        envOverrides = env
        secrets = SECRET_KEYS.mapNotNull { env[it] }.filter { it.length >= 8 }.distinct()
    }

    fun setWorkingDir(dir: File) {
        if (!dir.isDirectory) return
        baseDir = dir
        currentDir = dir
    }

    fun returnToBase() {
        currentDir = baseDir
    }

    val movedTo: File? get() = currentDir.takeIf { it.canonicalPath != baseDir.canonicalPath }

    fun writesOf(command: String): List<File> = ShellWrites.targets(command, currentDir, homeDir)

    fun killRunning() {
        val target = running ?: return
        thread(name = "shell-kill") { target.kill() }
    }

    fun clearLog(sessionId: String? = null) {
        _log.update { entries ->
            if (sessionId == null) emptyList() else entries.filterNot { it.sessionId == sessionId }
        }
    }

    suspend fun execute(
        command: String,
        timeoutSeconds: Long = 60L,
        asRoot: Boolean = false,
    ): ShellResult = withContext(Dispatchers.IO) {
        runMutex.withLock {
            val startedIn = currentDir.absolutePath
            val result = try {
                if (asRoot) runScript(command.trim(), timeoutSeconds, asRoot = true)
                else dispatch(command.trim(), timeoutSeconds)
            } catch (e: CancellationException) {
                record(startedIn, command, _liveOutput.value, EXIT_CANCELLED)
                throw e
            } catch (e: Exception) {
                ShellResult(1, "Could not run the command: ${e.message}")
            } finally {
                _liveOutput.value = ""
            }
            val clean = result.copy(output = redact(result.output))
            record(startedIn, command, clean.output, clean.exitCode)
            clean
        }
    }

    private suspend fun dispatch(command: String, timeoutSeconds: Long): ShellResult {
        if (command.isEmpty()) return ShellResult(0, "")
        val backend = packages
        val segments = if (ShellSyntax.isCompound(command)) emptyList() else ShellSyntax.split(command)
        if (backend == null || segments.none { isPackageCommand(it.text) }) {
            return runScript(withInterpreters(command, segments), timeoutSeconds)
        }

        val output = StringBuilder()
        var exit = 0
        for (segment in segments) {
            val skip = (segment.connector == "&&" && exit != 0) || (segment.connector == "||" && exit == 0)
            if (skip) continue
            val result = if (isPackageCommand(segment.text)) backend.run(ShellSyntax.words(ShellSyntax.withoutRedirects(ShellSyntax.unwrapped(segment.text))))
            else runScript(segment.text, timeoutSeconds)
            output.append(result.output)
            if (result.output.isNotEmpty() && !result.output.endsWith("\n")) output.append('\n')
            exit = result.exitCode
        }
        return ShellResult(exit, output.toString())
    }

    private fun isPackageCommand(segment: String): Boolean =
        ShellSyntax.words(ShellSyntax.unwrapped(segment)).firstOrNull() in PACKAGE_COMMANDS

    private fun withInterpreters(command: String, segments: List<ShellSyntax.Segment>): String {
        val only = segments.singleOrNull() ?: return command
        val word = ShellSyntax.words(only.text).firstOrNull()?.takeIf { "/" in it } ?: return command
        val file = if (word.startsWith("/")) File(word) else File(currentDir, word)
        if (!file.isFile) return command
        val shebang = runCatching {
            file.inputStream().use { input ->
                val bytes = ByteArray(256)
                val n = input.read(bytes)
                if (n < 2) "" else String(bytes, 0, n).lineSequence().first().trim()
            }
        }.getOrDefault("")
        if (!shebang.startsWith("#!")) return if (word.endsWith(".sh") && !file.canExecute()) "sh $command" else command
        val parts = shebang.removePrefix("#!").trim().split(Regex("\\s+"))
        val interpreter = parts.firstOrNull().orEmpty()
        if (File(interpreter).exists() && file.canExecute()) return command
        val name = File(interpreter).name
        val runner = if (name == "env") parts.getOrNull(1) ?: return command else name
        return "$runner $command"
    }

    private suspend fun runScript(command: String, timeoutSeconds: Long, asRoot: Boolean = false): ShellResult {
        stateDir.mkdirs()
        val id = sequence.incrementAndGet()
        val pidFile = File(stateDir, "shell-$id.pid")
        val cwdFile = File(stateDir, "shell-$id.cwd")
        val script = buildString {
            append("echo \$\$ > ").append(ShellSyntax.quote(pidFile.path)).append('\n')
            append("trap ").append(ShellSyntax.quote("pwd -P > ${ShellSyntax.quote(cwdFile.path)}")).append(" EXIT\n")
            append(packages?.prelude().orEmpty()).append('\n')
            append(command).append('\n')
        }
        val argv = if (asRoot) listOf("su", "-c", command) else sessionLeader() + listOf(shellPath, "-c", script)
        val process = ProcessBuilder(argv)
            .directory(currentDir.takeIf { it.isDirectory } ?: homeDir)
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
            .also { if (!asRoot) it.environment().putAll(environment(it.environment(), command)) }
            .start()
        val handle = Running(process, pidFile, shellPath)
        running = handle

        val buffer = OutputBuffer()
        val reader = thread(name = "shell-output", isDaemon = true) {
            runCatching {
                process.inputStream.reader().use { input ->
                    val chunk = CharArray(8192)
                    var published = 0L
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        buffer.append(String(chunk, 0, n))
                        val now = System.nanoTime()
                        if (now - published > LIVE_INTERVAL_NS) {
                            published = now
                            _liveOutput.value = redact(buffer.lastChars(LIVE_CHARS))
                        }
                    }
                }
            }
        }

        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (!process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
                currentCoroutineContext().ensureActive()
                if (System.nanoTime() > deadline) {
                    handle.kill()
                    reader.join(READER_GRACE_MS)
                    return ShellResult(EXIT_TIMEOUT, "${buffer}\nTimed out after ${timeoutSeconds}s")
                }
            }
            reader.join(READER_GRACE_MS)
            if (!asRoot) {
                runCatching { File(cwdFile.readText().trimEnd('\n')) }.getOrNull()
                    ?.takeIf { it.path.isNotEmpty() && it.isDirectory }?.let { currentDir = it }
            }
            return ShellResult(process.exitValue(), buffer.toString())
        } finally {
            if (process.isAlive) handle.kill()
            running = null
            pidFile.delete()
            cwdFile.delete()
        }
    }

    private fun sessionLeader(): List<String> =
        SETSID_PATHS.firstOrNull { File(it).canExecute() }?.let { listOf(it) }.orEmpty()

    private fun environment(base: Map<String, String>, command: String): Map<String, String> {
        val env = HashMap<String, String>()
        env["HOME"] = homeDir.absolutePath
        env["TMPDIR"] = stateDir.absolutePath
        env["TERM"] = "dumb"
        env["PAGER"] = "cat"
        env["GIT_PAGER"] = "cat"
        env["GIT_TERMINAL_PROMPT"] = "0"
        packages?.environment()?.let { env.putAll(it) }
        val path = packages?.binPaths().orEmpty() + (base["PATH"] ?: "/system/bin:/system/xbin:/vendor/bin")
        env["PATH"] = path.joinToString(":")
        env.putAll(if (ShellSyntax.runsGit(command)) envOverrides else envOverrides - SECRET_KEYS)
        return env
    }

    private fun redact(text: String): String = secrets.fold(text) { acc, secret -> acc.replace(secret, "***") }

    private fun record(cwd: String, command: String, output: String, exitCode: Int) {
        if (command.isBlank()) return
        val entry = ShellLogEntry(
            cwd = cwd,
            command = redact(command.trim()),
            output = output.take(LOG_CHARS),
            exitCode = exitCode,
            seq = sequence.incrementAndGet(),
            sessionId = sessionTag,
        )
        _log.update { (it + entry).takeLast(LOG_ENTRIES) }
    }

    companion object {
        const val EXIT_TIMEOUT = 124
        const val EXIT_CANCELLED = 130
        private const val POLL_MS = 60L
        private const val READER_GRACE_MS = 1_000L
        private const val LIVE_INTERVAL_NS = 100_000_000L
        private const val LIVE_CHARS = 1_200
        private const val LOG_CHARS = 8_000
        private const val LOG_ENTRIES = 200
        private val PACKAGE_COMMANDS = setOf("pkg", "apt", "apt-get")
        private val SECRET_KEYS = setOf("GH_TOKEN", "GITHUB_TOKEN")
        private val SETSID_PATHS = listOf("/system/bin/setsid", "/usr/bin/setsid")
    }
}
