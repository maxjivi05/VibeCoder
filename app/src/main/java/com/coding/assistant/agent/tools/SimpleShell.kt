package com.coding.assistant.agent.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Pure-Kotlin shell that handles command parsing, built-ins, pipes, redirects,
 * and external command execution — no dependency on /system/bin/sh.
 */
class SimpleShell(private val context: Context?) {

    data class ShellResult(
        val exitCode: Int,
        val output: String,
    )

    /** One entry in the observable shell activity log (for the Shell view). */
    data class ShellLogEntry(
        val cwd: String,
        val command: String,
        val output: String,
        val exitCode: Int,
        val seq: Long,
        val sessionId: String,
    )

    /** The chat session these commands belong to, so the Shell view can scope to it. */
    @Volatile
    var sessionTag: String = ""

    private var currentDir: File
    private var envOverrides: Map<String, String> = mapOf(
        "GIT_TERMINAL_PROMPT" to "0",
    )
    var busyBox: BusyBoxManager? = null

    private val _log = MutableStateFlow<List<ShellLogEntry>>(emptyList())
    /** Observable log of every command the agent/session ran through this shell. */
    val log: StateFlow<List<ShellLogEntry>> = _log
    private var logSeq = 0L

    // Live child processes, so we can terminate them when the user clears the shell.
    private val runningProcesses = java.util.Collections.synchronizedSet(mutableSetOf<Process>())

    private fun track(p: Process) { runningProcesses.add(p) }
    private fun untrack(p: Process) { runningProcesses.remove(p) }

    /** Terminate any shell commands currently executing. */
    fun killRunning() {
        val snapshot = synchronized(runningProcesses) { runningProcesses.toList() }
        for (p in snapshot) runCatching { p.destroyForcibly() }
        runningProcesses.clear()
    }

    private fun record(command: String, output: String, exitCode: Int) {
        if (command.isBlank()) return
        val entry = ShellLogEntry(
            cwd = currentDir.absolutePath,
            command = command,
            output = output.take(8000),
            exitCode = exitCode,
            seq = logSeq++,
            sessionId = sessionTag,
        )
        _log.value = (_log.value + entry).takeLast(400)
    }

    /** Clear the shell log — a specific session's entries, or all when null. */
    fun clearLog(sessionId: String? = null) {
        _log.value = if (sessionId == null) emptyList()
        else _log.value.filterNot { it.sessionId == sessionId }
    }

    fun setEnvOverrides(env: Map<String, String>) {
        envOverrides = env
    }

    init {
        currentDir = context?.filesDir ?: File("/")
    }

    fun getWorkingDir(): String = currentDir.absolutePath

    fun execute(commandLine: String, timeoutSeconds: Long = 30L): ShellResult {
        // Support command sequencing (&&, ||, ;) so build commands work:
        //   gcc a.c -o a && ./a        make && ./run || echo failed
        // Each segment is a pipeline (executeInternal handles | and redirects). We must
        // split sequence operators FIRST so "||" isn't mis-split by the pipe splitter.
        val segments = splitSequence(commandLine.trim())
        if (segments.isEmpty()) {
            record(commandLine.trim(), "", 0)
            return ShellResult(0, "")
        }
        val out = StringBuilder()
        var lastExit = 0
        for ((connector, segment) in segments) {
            val shouldRun = when (connector) {
                "&&" -> lastExit == 0
                "||" -> lastExit != 0
                else -> true            // first segment, or ";"
            }
            if (!shouldRun) continue
            val r = executeInternal(segment, timeoutSeconds)
            out.append(r.output)
            lastExit = r.exitCode
        }
        val result = ShellResult(lastExit, out.toString())
        record(commandLine.trim(), result.output, result.exitCode)
        return result
    }

    /**
     * Split a command line into segments on top-level &&, ||, ; (respecting quotes).
     * Returns (connector-before-segment, segment); connector is "" for the first.
     */
    private fun splitSequence(input: String): List<Pair<String, String>> {
        val segs = mutableListOf<Pair<String, String>>()
        val cur = StringBuilder()
        var connector = ""
        var inQuote: Char? = null
        var i = 0
        fun push() {
            val s = cur.toString().trim()
            if (s.isNotEmpty()) segs.add(connector to s)
            cur.clear()
        }
        while (i < input.length) {
            val c = input[i]
            if (inQuote != null) {
                cur.append(c)
                if (c == inQuote) inQuote = null
                i++
                continue
            }
            when {
                c == '\'' || c == '"' -> { cur.append(c); inQuote = c }
                c == '\\' -> { cur.append(c); if (i + 1 < input.length) { cur.append(input[i + 1]); i++ } }
                c == '&' && input.getOrNull(i + 1) == '&' -> { push(); connector = "&&"; i++ }
                c == '|' && input.getOrNull(i + 1) == '|' -> { push(); connector = "||"; i++ }
                c == ';' -> { push(); connector = ";" }
                else -> cur.append(c)
            }
            i++
        }
        push()
        return segs
    }

    private fun executeInternal(commandLine: String, timeoutSeconds: Long = 30L): ShellResult {
        val trimmed = commandLine.trim()
        if (trimmed.isBlank()) return ShellResult(0, "")

        val stdout = StringBuilder()
        var exitCode = 0

        try {
            // Split on pipes (handle quoting)
            val pipeline = splitPipeline(trimmed)
            var lastOutput: String? = null

            for ((i, cmdText) in pipeline.withIndex()) {
                val isLast = i == pipeline.lastIndex
                val (redirectOp, redirectTarget, cmd) = parseRedirects(cmdText)

                val parts = tokenize(cmd)
                if (parts.isEmpty()) continue

                val builtinResult = tryBuiltin(parts)
                if (builtinResult != null) {
                    lastOutput = builtinResult
                    if (!isLast) continue else stdout.append(builtinResult)
                    continue
                }

                // External command
                val cmdName = parts[0]

                // Lazily provision BusyBox if the agent invokes a known applet before
                // it has been installed (e.g. `sed`, `awk`, `tar`, `wget`).
                busyBox?.let { bb ->
                    if (!bb.isInstalled && bb.isKnownApplet(cmdName)) {
                        kotlinx.coroutines.runBlocking { bb.ensureInstalled() }
                    }
                }

                val program = resolveProgram(cmdName)
                val args: Array<String>

                // If resolved to busybox binary and cmd is an applet, run `busybox <cmd> <args>`
                if (busyBox?.isBusyboxApplet(cmdName) == true && program == busyBox!!.busyboxBinary.absolutePath) {
                    args = arrayOf(cmdName, *parts.drop(1).toTypedArray())
                } else if ((cmdName == "tcc" || program.endsWith("/tcc")) && busyBox != null) {
                    // Auto-inject TCC's runtime + header paths so `tcc -run file.c` compiles
                    // and runs in-process (the only working on-device C compiler here).
                    args = arrayOf(*busyBox!!.tccFlags().toTypedArray(), *parts.drop(1).toTypedArray())
                } else {
                    args = parts.drop(1).toTypedArray()
                }

                // Scripts on shared storage (/sdcard) can't be execve'd directly — that
                // filesystem is mounted noexec, so `./build.sh` fails with EACCES (error=13)
                // regardless of the +x bit. Run the script THROUGH its interpreter instead
                // (the interpreter is exec'd from an exec-OK path and reads the script as
                // data). Honors the #! shebang; falls back to sh for a bare .sh file.
                val interp = scriptInterpreter(program)
                val execProgram = interp?.firstOrNull() ?: program
                val execArgs = if (interp != null)
                    arrayOf(*interp.drop(1).toTypedArray(), program, *args) else args

                // On hardened devices exec from app-writable storage may be blocked by
                // SELinux; route our own downloaded binaries through the dynamic linker.
                val argv = execArgv(execProgram, execArgs)

                val managed = busyBox?.ownsManagedPath(execProgram) == true
                val process = ProcessBuilder(argv)
                    .directory(currentDir)
                    .also { pb -> applyExecEnv(pb, managed) }
                    .let { pb ->
                        if (redirectOp == ">" && redirectTarget != null) {
                            pb.redirectOutput(ProcessBuilder.Redirect.to(File(redirectTarget)))
                        } else if (redirectOp == ">>" && redirectTarget != null) {
                            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(File(redirectTarget)))
                        }
                        pb
                    }
                    .also { pb ->
                        if (lastOutput != null && i > 0) {
                            // Pipe input from previous command's output
                        }
                    }
                    .let { pb ->
                        if (lastOutput != null && i > 0) {
                            pb.redirectInput(ProcessBuilder.Redirect.PIPE)
                        }
                        pb
                    }
                    .redirectErrorStream(true)
                    .start()
                track(process)

                // Pipe stdin from previous output
                if (lastOutput != null && i > 0) {
                    process.outputStream.write(lastOutput.toByteArray(Charsets.UTF_8))
                    process.outputStream.close()
                }

                val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    untrack(process)
                    return ShellResult(124, "Timed out after ${timeoutSeconds}s")
                }

                lastOutput = process.inputStream.bufferedReader().readText()
                exitCode = process.exitValue()
                untrack(process)

                if (!isLast) continue

                if (redirectOp == "|" || isLast) {
                    stdout.append(lastOutput)
                }

                if (exitCode != 0 && !isLast) break
            }

            // Handle final redirect to file
            val lastPipe = pipeline.lastOrNull()?.let { parseRedirects(it) }
            if (lastPipe != null && (lastPipe.first == ">" || lastPipe.first == ">>") && lastPipe.second != null) {
                val targetFile = File(resolvePath(lastPipe.second!!))
                targetFile.parentFile?.mkdirs()
                targetFile.writeText(stdout.toString())
                return ShellResult(0, "Output written to ${targetFile.absolutePath}")
            }

            return ShellResult(exitCode, stdout.toString())
        } catch (e: Exception) {
            return ShellResult(1, "Error: ${e.message}")
        }
    }

    // ==================================================================
    // BUILT-IN COMMANDS
    // ==================================================================

    private fun tryBuiltin(parts: List<String>): String? {
        return when (parts[0]) {
            "cd" -> {
                val target = parts.getOrElse(1) { "~" }
                val dir = File(resolvePath(target))
                if (!dir.exists()) return "cd: $target: No such directory"
                if (!dir.isDirectory) return "cd: $target: Not a directory"
                currentDir = dir.canonicalFile
                ""
            }
            "pwd" -> currentDir.absolutePath + "\n"
            "echo" -> parts.drop(1).joinToString(" ") + "\n"
            "exit" -> ""
            "ls" -> {
                // Parse flags (support -l, -a, -F, and combined like -la); ignore others.
                val flagChars = parts.drop(1).filter { it.startsWith("-") && it != "-" }
                    .joinToString("") { it.removePrefix("-") }
                val showAll = 'a' in flagChars
                val longFmt = 'l' in flagChars
                val classify = 'F' in flagChars
                val target = parts.drop(1).firstOrNull { !it.startsWith("-") } ?: "."
                val dir = File(resolvePath(target))
                if (!dir.exists()) return "ls: $target: No such file or directory\n"
                if (!dir.isDirectory) return formatLsEntry(dir, longFmt, classify) + "\n"
                val entries = dir.listFiles()
                    ?.filter { showAll || !it.name.startsWith(".") }
                    ?.sortedBy { it.name.lowercase() }
                    ?: return "\n"
                if (entries.isEmpty()) "\n"
                else entries.joinToString("\n") { formatLsEntry(it, longFmt, classify) } + "\n"
            }
            "mkdir" -> {
                val target = parts.getOrElse(1) { return "mkdir: missing operand" }
                val dir = File(resolvePath(target))
                val parents = parts.contains("-p")
                if (parents) { dir.mkdirs() } else { dir.mkdir() }
                ""
            }
            "rm" -> {
                val recursive = parts.contains("-r") || parts.contains("-rf")
                val force = parts.contains("-f") || parts.contains("-rf")
                val targets = parts.drop(1).filter { !it.startsWith("-") }
                for (t in targets) {
                    val f = File(resolvePath(t))
                    if (!f.exists() && force) continue
                    if (f.isDirectory && recursive) f.deleteRecursively()
                    else if (f.isFile) f.delete()
                }
                ""
            }
            "cp" -> {
                val target = parts.getOrNull(1) ?: return "cp: missing file operand"
                val dest = parts.getOrNull(2) ?: return "cp: missing destination"
                val srcFile = File(resolvePath(target))
                val destFile = File(resolvePath(dest))
                if (!srcFile.exists()) return "cp: $target: No such file"
                if (srcFile.isDirectory) {
                    srcFile.copyRecursively(destFile, overwrite = true)
                } else {
                    srcFile.copyTo(destFile, overwrite = true)
                }
                ""
            }
            "mv" -> {
                val target = parts.getOrNull(1) ?: return "mv: missing file operand"
                val dest = parts.getOrNull(2) ?: return "mv: missing destination"
                val srcFile = File(resolvePath(target))
                val destFile = File(resolvePath(dest))
                if (!srcFile.exists()) return "mv: $target: No such file"
                srcFile.renameTo(destFile)
                ""
            }
            "cat" -> {
                val target = parts.drop(1).firstOrNull { !it.startsWith("-") } ?: return ""
                val file = File(resolvePath(target))
                if (!file.exists()) return "cat: $target: No such file"
                // Bounded read so `cat hugefile` can't OOM the app.
                val cap = 512 * 1024
                val bytes = file.inputStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var remaining = cap
                    while (remaining > 0) {
                        val n = input.read(buf, 0, minOf(buf.size, remaining))
                        if (n == -1) break
                        out.write(buf, 0, n); remaining -= n
                    }
                    out.toByteArray()
                }
                val text = String(bytes, Charsets.UTF_8)
                if (file.length() > cap) "$text\n... (truncated at ${cap / 1024} KB)\n" else "$text\n"
            }
            "chmod" -> {
                // On Android without root, chmod is limited. Try using File.setExecutable/Readable/Writable.
                val modeStr = parts.getOrNull(1) ?: return "chmod: missing mode"
                val target = parts.getOrNull(2) ?: return "chmod: missing file operand"
                val file = File(resolvePath(target))
                if (!file.exists()) return "chmod: $target: No such file"
                val ownerExec = 'x' in modeStr || 'X' in modeStr
                val ownerWrite = 'w' in modeStr
                val ownerRead = 'r' in modeStr
                if (ownerExec) file.setExecutable(true, false)
                if (ownerWrite) file.setWritable(true, false)
                if (ownerRead) file.setReadable(true, false)
                ""
            }
            "touch" -> {
                val target = parts.getOrNull(1) ?: return ""
                File(resolvePath(target)).apply {
                    parentFile?.mkdirs()
                    if (!exists()) createNewFile()
                    setLastModified(System.currentTimeMillis())
                }
                ""
            }
            "find" -> {
                val root = parts.getOrNull(1)?.let { File(resolvePath(it)) } ?: currentDir
                val nameFilter = parts.drop(1).let { p ->
                    val idx = p.indexOf("-name")
                    if (idx >= 0 && idx + 1 < p.size) p[idx + 1] else null
                }
                val maxDepth = parts.drop(1).let { p ->
                    val idx = p.indexOf("-maxdepth")
                    if (idx >= 0 && idx + 1 < p.size) p[idx + 1].toIntOrNull() ?: 20 else 20
                }
                if (!root.exists()) return "find: '${parts.getOrNull(1) ?: "."}': No such file or directory\n"
                val results = mutableListOf<String>()
                fun walk(dir: File, depth: Int = 0) {
                    if (depth > maxDepth) return
                    val entries = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
                    for (e in entries) {
                        val matches = nameFilter?.let { e.name.matches(it.toRegex()) } ?: true
                        if (matches) results.add(e.absolutePath)
                        if (e.isDirectory) walk(e, depth + 1)
                    }
                }
                walk(root)
                results.joinToString("\n").plus("\n")
            }
            "grep" -> {
                val pattern = parts.getOrNull(1) ?: return "grep: missing pattern"
                val target = parts.getOrNull(2) ?: return ""
                val file = File(resolvePath(target))
                if (!file.exists()) return "grep: $target: No such file"
                val regex = try { pattern.toRegex() } catch (_: Exception) { return "grep: invalid pattern" }
                file.readLines().filter { it.contains(regex) }
                    .joinToString("\n").plus("\n")
            }
            "head" -> {
                val n = parts.drop(1).let { p ->
                    val idx = p.indexOf("-n")
                    if (idx >= 0 && idx + 1 < p.size) p[idx + 1].toIntOrNull() ?: 10 else 10
                }
                val target = parts.lastOrNull { !it.startsWith("-") } ?: return ""
                val file = File(resolvePath(target))
                if (!file.exists()) return "head: $target: No such file"
                file.readLines().take(n).joinToString("\n").plus("\n")
            }
            "sort" -> {
                val target = parts.getOrNull(1) ?: return ""
                val file = File(resolvePath(target))
                if (!file.exists()) return "sort: $target: No such file"
                file.readLines().sorted().joinToString("\n").plus("\n")
            }
            "wc" -> {
                val target = parts.getOrNull(1) ?: return ""
                val file = File(resolvePath(target))
                if (!file.exists()) return "wc: $target: No such file"
                val text = file.readText()
                val lines = text.count { it == '\n' }
                val words = text.split(Regex("\\s+")).size
                val chars = text.length
                " ${lines} ${words} ${chars} ${file.name}\n"
            }
            "uname" -> "Linux\n"
            "which" -> {
                val target = parts.getOrNull(1) ?: return ""
                val resolved = resolveProgram(target)
                if (resolved == target) return "$target not found\n"
                "$resolved\n"
            }
            "env", "printenv" -> {
                // Show the environment a spawned process ACTUALLY gets (Termux prefix env +
                // PATH + overrides), not the app's own process env — otherwise this misleads
                // (e.g. hides the $PREFIX/$HOME/$PATH that installed tools rely on).
                effectiveEnv().entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n"
            }
            "whoami" -> "shell\n"
            "id" -> "uid=0(shell) gid=0(shell)\n"
            "pkg", "apt", "apt-get" -> runPkg(parts)
            else -> null
        }
    }

    // ==================================================================
    // PACKAGE MANAGER (pkg / apt / apt-get)
    // ==================================================================

    private fun runPkg(parts: List<String>): String {
        val bb = busyBox ?: return "pkg: package backend not available\n"
        // Ignore common flags like -y/--yes/-q and pick the first real subcommand + operand.
        val words = parts.drop(1).filter { !it.startsWith("-") }
        val subcommand = words.getOrNull(0)?.lowercase()
            ?: return "Usage: pkg [install|remove|list|search|info|update] [package]\n"

        return when (subcommand) {
            "install", "add", "i" -> {
                val targets = words.drop(1)
                if (targets.isEmpty()) return "Usage: pkg install <package> [package...]\n"
                buildString {
                    for (pkg in targets) {
                        append(kotlinx.coroutines.runBlocking { bb.installPackage(pkg) })
                        append("\n")
                    }
                }
            }
            "remove", "uninstall", "rm", "del" -> {
                val targets = words.drop(1)
                if (targets.isEmpty()) return "Usage: pkg remove <package>\n"
                targets.joinToString("\n") { bb.removePackage(it) } + "\n"
            }
            "list", "list-installed" -> {
                val installed = bb.getInstalledPackages()
                buildString {
                    appendLine("Installed packages:")
                    if (installed.isEmpty()) appendLine("  (none — run 'pkg install busybox' to bootstrap)")
                    else installed.forEach { appendLine("  $it") }
                }
            }
            "list-all", "available" -> {
                buildString {
                    appendLine("Available packages:")
                    bb.getAvailablePackages().forEach { name ->
                        val mark = if (bb.isPackageInstalled(name)) " [installed]" else ""
                        appendLine("  $name$mark")
                    }
                }
            }
            "search", "find" -> {
                val query = words.getOrNull(1) ?: return "Usage: pkg search <query>\n"
                val matches = kotlinx.coroutines.runBlocking { bb.searchPackages(query) }
                if (matches.isEmpty()) "No packages match '$query'\n"
                else matches.take(60).joinToString("\n") { name ->
                    val desc = bb.describePackage(name)
                    if (desc != null) "$name - $desc" else name
                } + "\n"
            }
            "info", "show" -> {
                val pkg = words.getOrNull(1) ?: return "Usage: pkg info <package>\n"
                val desc = bb.describePackage(pkg) ?: return "Unknown package: $pkg\n"
                val state = if (bb.isPackageInstalled(pkg)) "installed" else "not installed"
                "$pkg ($state)\n  $desc\n"
            }
            "update", "upgrade" -> {
                // Built-in repo — "update" just ensures busybox is provisioned.
                kotlinx.coroutines.runBlocking { bb.ensureInstalled() } +
                    "\nPackage repository is built-in; use 'pkg list-all' to see everything available.\n"
            }
            else -> "Unknown subcommand: $subcommand. Usage: pkg [install|remove|list|search|info|update] [package]\n"
        }
    }

    // ==================================================================
    // PARSING
    // ==================================================================

    private fun splitPipeline(input: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var inQuote: Char? = null
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (inQuote != null) {
                if (c == inQuote) { inQuote = null }
                else if (c == '\\' && inQuote == '"') { current.append(input.getOrElse(i + 1) { c }); i++ }
                else { current.append(c) }
            } else {
                when (c) {
                    '\'', '"' -> { inQuote = c }
                    '|' -> { parts.add(current.toString().trim()); current.clear() }
                    '\\' -> { current.append(input.getOrElse(i + 1) { c }); i++ }
                    else -> { current.append(c) }
                }
            }
            i++
        }
        val last = current.toString().trim()
        if (last.isNotEmpty()) parts.add(last)
        return parts
    }

    private fun parseRedirects(input: String): Triple<String, String?, String> {
        // Returns (operator, targetFile, cleanedCommand)
        val stdout = StringBuilder()
        var redirectOp = ""
        var redirectTarget: String? = null
        var inQuote: Char? = null
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (inQuote != null) {
                stdout.append(c)
                if (c == inQuote) inQuote = null
            } else {
                when (c) {
                    '\'', '"' -> { stdout.append(c); inQuote = c }
                    '>' -> {
                        val op = if (i + 1 < input.length && input[i + 1] == '>') ">>" else ">"
                        val skip = if (op == ">>") 2 else 1
                        redirectOp = op
                        redirectTarget = input.substring(i + skip).trim()
                            .replaceFirst(Regex("[12]>&\\d+|&\\d+"), "").trim()
                        // Find the start of redirection target
                        var j = i + skip
                        while (j < input.length && input[j].isWhitespace()) j++
                        redirectTarget = input.substring(j).trim()
                        // Remove anything after the redirect target that looks like another redirect or command
                        redirectTarget = redirectTarget.split(Regex("\\s+")).firstOrNull()
                            ?.takeIf { it.isNotBlank() }
                        break
                    }
                    else -> stdout.append(c)
                }
            }
            i++
        }
        val cmd = stdout.toString().trim()
        return Triple(redirectOp, redirectTarget, cmd)
    }

    private fun tokenize(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuote: Char? = null
        var escaped = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (escaped) { current.append(c); escaped = false; i++; continue }
            if (c == '\\') { escaped = true; i++; continue }
            if (inQuote != null) {
                if (c == inQuote) { inQuote = null }
                else { current.append(c) }
            } else {
                when (c) {
                    '\'', '"' -> inQuote = c
                    ' ', '\t' -> {
                        if (current.isNotEmpty()) { tokens.add(current.toString()); current.clear() }
                    }
                    else -> current.append(c)
                }
            }
            i++
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private fun resolvePath(path: String): String {
        if (path == "~") return context?.filesDir?.absolutePath ?: "/"
        val file = File(path)
        if (file.isAbsolute) return path
        return File(currentDir, path).absolutePath.normalizePath()
    }

    private fun String.normalizePath(): String {
        val parts = this.split("/").fold(mutableListOf<String>()) { acc, p ->
            when (p) {
                ".", "" -> { /* skip */ }
                ".." -> if (acc.isNotEmpty()) acc.removeAt(acc.lastIndex)
                else -> acc.add(p)
            }
            acc
        }
        return "/" + parts.joinToString("/")
    }

    /**
     * Build the argv for exec. Binaries we downloaded into the app's private bin dir
     * are launched through the system dynamic linker, which is the reliable way to
     * run a PIE executable from app-writable storage on modern (SELinux-enforcing)
     * Android. System binaries are exec'd directly.
     */
    /**
     * The environment a spawned process actually receives: the app's env + the Termux prefix
     * env (PREFIX, HOME, TMPDIR, LD_LIBRARY_PATH, GIT and SSL vars) + the managed bin dirs
     * prepended to PATH + user overrides. Single source of truth so the `env` builtin and real
     * execs agree.
     */
    private fun effectiveEnv(managed: Boolean = false): Map<String, String> {
        val env = HashMap(System.getenv())
        // Termux binaries need PREFIX/LD_LIBRARY_PATH etc. to find their libs.
        busyBox?.getExecEnv()?.let { env.putAll(it) }
        // Prepend our managed bin dirs so installed `node`, `python`, `git`, clang, applets win.
        busyBox?.getBinPaths()?.let { paths ->
            if (paths.isNotEmpty()) {
                val existing = env["PATH"] ?: "/system/bin:/system/xbin:/vendor/bin"
                env["PATH"] = (paths + existing).joinToString(":")
            }
        }
        // NOTE: we deliberately do NOT set the termux-exec LD_PRELOAD shim anymore. At
        // targetSdk 28 the process can execve app-storage binaries and their children directly
        // (untrusted_app_27 domain), so the shim is unnecessary — and worse, loading it made
        // clang/others re-exec through a broken [launcher] path and fail with exit 127.
        env.putAll(envOverrides)
        return env
    }

    private fun applyExecEnv(
        pb: ProcessBuilder,
        managed: Boolean = false,
        extraEnv: Map<String, String> = emptyMap(),
    ) {
        pb.environment().putAll(effectiveEnv(managed))
        pb.environment().putAll(extraEnv)
    }

    fun setWorkingDir(dir: File) {
        if (dir.isDirectory) currentDir = dir.canonicalFile
    }

    /** True if [command] resolves to a real executable (installed package/applet/system). */
    fun isCommandAvailable(command: String): Boolean {
        val resolved = resolveProgram(command)
        return resolved != command && File(resolved).exists()
    }

    /**
     * Run a program by argv (no shell parsing), resolving it from managed bin dirs and
     * launching Termux binaries through the linker with the right environment. Used by
     * workspace/git operations that must not depend on the system PATH.
     */
    fun exec(
        argv: List<String>,
        workingDir: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutSeconds: Long = 180L,
    ): ShellResult {
        if (argv.isEmpty()) return ShellResult(0, "")
        val cmdName = argv[0]

        // Lazily provision BusyBox if a known applet is invoked before install.
        busyBox?.let { bb ->
            if (!bb.isInstalled && bb.isKnownApplet(cmdName)) {
                kotlinx.coroutines.runBlocking { bb.ensureInstalled() }
            }
        }

        val program = resolveProgram(cmdName)
        val realArgs = if (busyBox?.isBusyboxApplet(cmdName) == true &&
            program == busyBox!!.busyboxBinary.absolutePath
        ) {
            arrayOf(cmdName, *argv.drop(1).toTypedArray())
        } else {
            argv.drop(1).toTypedArray()
        }

        return try {
            val managed = busyBox?.ownsManagedPath(program) == true
            val process = ProcessBuilder(execArgv(program, realArgs))
                .directory(workingDir ?: currentDir)
                .also { pb -> applyExecEnv(pb, managed, extraEnv) }
                .redirectErrorStream(true)
                .start()
            track(process)
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                untrack(process)
                record(argv.joinToString(" "), "Timed out after ${timeoutSeconds}s", 124)
                return ShellResult(124, "Timed out after ${timeoutSeconds}s")
            }
            val out = process.inputStream.bufferedReader().readText()
            val code = process.exitValue()
            untrack(process)
            record(argv.joinToString(" "), out, code)
            ShellResult(code, out)
        } catch (e: Exception) {
            record(argv.joinToString(" "), "Error: ${e.message}", 1)
            ShellResult(1, "Error: ${e.message}")
        }
    }

    private fun execArgv(program: String, args: Array<String>): List<String> {
        // With targetSdk 27 (untrusted_app_27 domain) the process has execute_no_trans on
        // app_data_file, so binaries — and the children they spawn — execve directly from app
        // storage. So we run them straight, WITHOUT the old `/system/bin/linker64 <prog>`
        // wrapper: that wrapper made /proc/self/exe and argv[0] point at the linker, which
        // breaks self-locating toolchains (clang finding cc1, git finding its helpers). Termux
        // binaries here carry PT_INTERP=/system/bin/linker64, so a direct exec loads correctly
        // via LD_LIBRARY_PATH (set in applyExecEnv).
        return listOf(execReady(program), *args)
    }

    /**
     * Shared storage (/sdcard, /storage/emulated) is mounted noexec, so a binary the user
     * built INTO their workspace there can't be execve'd. If [program] is such a binary, copy
     * it into app-private storage (exec-OK) and return that path so it runs transparently;
     * otherwise return it unchanged. Cached by source path+mtime+size so repeat runs are cheap.
     * (Scripts on /sdcard are already handled by [scriptInterpreter], which runs them through an
     * interpreter rather than exec'ing the file, so they never reach here.)
     */
    private fun execReady(program: String): String {
        val onSharedStorage = program.startsWith("/storage/") ||
            program.startsWith("/sdcard/") || program.startsWith("/mnt/")
        if (!onSharedStorage) return program
        val src = File(program)
        val fd = context?.filesDir ?: return program
        if (!src.isFile) return program
        return runCatching {
            val cache = File(fd, ".execcache").apply { mkdirs() }
            val dst = File(cache, "${src.name}-${src.lastModified()}-${src.length()}")
            if (!dst.exists()) { src.copyTo(dst, overwrite = true); dst.setExecutable(true, false) }
            dst.absolutePath
        }.getOrDefault(program)
    }

    /**
     * If [program] is a script that can't be run by direct execve (it lives on noexec
     * shared storage, or lacks +x), return the interpreter argv to run it THROUGH —
     * e.g. `["/…/bash"]` or `["/…/busybox", "sh"]` — else null. The interpreter reads the
     * script as ordinary data, so the noexec restriction on the script file never applies.
     * Honors the `#!` shebang (including `/usr/bin/env <interp>`); falls back to `sh` for a
     * bare `.sh`/`.bash` file. Only inspected for path-like / .sh targets so bare-name ELF
     * commands (ls, node, …) aren't needlessly read.
     */
    private fun scriptInterpreter(program: String): List<String>? {
        val looksLikeScript = program.contains("/") ||
            program.endsWith(".sh") || program.endsWith(".bash")
        if (!looksLikeScript) return null
        val f = File(program)
        if (!f.isFile || !f.canRead()) return null

        val firstLine = runCatching {
            f.inputStream().use { ins ->
                val buf = ByteArray(256)
                val n = ins.read(buf)
                if (n <= 0) "" else String(buf, 0, n, Charsets.UTF_8).substringBefore('\n').trim()
            }
        }.getOrDefault("")

        var interpName: String
        val interpArgs: List<String>
        when {
            firstLine.startsWith("#!") -> {
                val toks = firstLine.removePrefix("#!").trim()
                    .split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (toks.isEmpty()) return null
                var name = File(toks[0]).name        // /usr/bin/python3 -> python3
                var rest = toks.drop(1)
                if (name == "env" && rest.isNotEmpty()) { name = rest.first(); rest = rest.drop(1) }
                interpName = name; interpArgs = rest
            }
            program.endsWith(".sh") || program.endsWith(".bash") -> {
                interpName = "sh"; interpArgs = emptyList()
            }
            else -> return null   // path-like but not a shebang script (e.g. an ELF binary)
        }

        // Resolve the interpreter to something runnable; if it's missing (e.g. bash not
        // installed) fall back to a POSIX shell so the script still runs.
        var path = resolveProgram(interpName)
        val runnable = File(path).exists() || busyBox?.isBusyboxApplet(interpName) == true
        if (!runnable) { interpName = "sh"; path = resolveProgram("sh") }

        // BusyBox applets must be dispatched as `busybox <applet>`.
        return if (busyBox?.isBusyboxApplet(interpName) == true &&
            path == busyBox?.busyboxBinary?.absolutePath) {
            listOf(path, interpName) + interpArgs
        } else {
            listOf(path) + interpArgs
        }
    }

    /** POSIX single-quote a shell word so it passes through /system/bin/sh -c verbatim. */
    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun systemLinker(): String? {
        val is64 = android.os.Build.SUPPORTED_ABIS.firstOrNull()?.let {
            it.contains("64") // arm64-v8a, x86_64
        } ?: true
        val candidates = if (is64) {
            listOf("/system/bin/linker64", "/system/bin/linker")
        } else {
            listOf("/system/bin/linker", "/system/bin/linker64")
        }
        return candidates.firstOrNull { File(it).exists() }
    }

    /** Format one directory entry for `ls`, honoring -l (long) and -F (classify). */
    private fun formatLsEntry(f: File, longFmt: Boolean, classify: Boolean): String {
        val suffix = when {
            !classify -> ""
            f.isDirectory -> "/"
            f.canExecute() -> "*"
            else -> ""
        }
        val name = f.name + suffix
        if (!longFmt) return name
        val type = if (f.isDirectory) "d" else "-"
        val perm = buildString {
            append(if (f.canRead()) "r" else "-")
            append(if (f.canWrite()) "w" else "-")
            append(if (f.canExecute()) "x" else "-")
        }
        val size = if (f.isDirectory) 0L else f.length()
        return "$type$perm  ${size.toString().padStart(9)}  $name"
    }

    private fun resolveProgram(name: String): String {
        if (name.contains("/")) return name

        val candidates = mutableListOf<String>()
        // 1. Real installed packages first (Termux $PREFIX/bin: node, python, coreutils…)
        busyBox?.getBinPaths()?.forEach { path -> candidates.add("$path/$name") }
        // 2. System toolbox
        candidates.add("/system/bin/$name")
        candidates.add("/system/xbin/$name")
        candidates.add("/vendor/bin/$name")

        for (c in candidates) {
            if (File(c).exists()) return c
        }

        // 3. Last resort: dispatch as a BusyBox applet (single binary, no symlink needed)
        if (busyBox?.isBusyboxApplet(name) == true) {
            return busyBox!!.busyboxBinary.absolutePath
        }
        return name
    }
}
