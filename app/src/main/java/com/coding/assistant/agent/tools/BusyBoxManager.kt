package com.coding.assistant.agent.tools

import android.content.Context
import android.system.Os
import java.io.File

class BusyBoxManager(context: Context) : SimpleShell.PackageBackend {
    val termux = TermuxRepository(context)

    private val appletDir: File get() = File(termux.prefix, "libexec/vibecoder-applets")

    val busyboxBinary: File get() = File(termux.binDir, "busybox")

    val isInstalled: Boolean get() = busyboxBinary.exists()

    private val highlighted = mapOf(
        "busybox" to "Tiny single-binary UNIX utilities (~300 applets)",
        "coreutils" to "GNU core utilities (ls, cp, mv, cat, …)",
        "findutils" to "find / xargs",
        "grep" to "GNU grep / egrep / fgrep",
        "sed" to "GNU stream editor",
        "gawk" to "GNU awk",
        "tar" to "tar archiver",
        "gzip" to "gzip / gunzip",
        "xz-utils" to "xz / unxz",
        "unzip" to "unzip",
        "diffutils" to "diff / cmp",
        "patch" to "patch",
        "wget" to "wget downloader",
        "curl" to "curl HTTP client",
        "vim" to "vim editor",
        "less" to "less pager",
        "git" to "Git version control",
        "openssh" to "ssh / scp / sshd",
        "nodejs" to "Node.js JavaScript runtime + npm",
        "python" to "Python 3 interpreter + pip",
        "clang" to "C/C++ compiler",
        "make" to "GNU make",
        "ruby" to "Ruby interpreter",
        "golang" to "Go toolchain",
        "rust" to "Rust toolchain",
    )

    private val aliases = mapOf(
        "awk" to "gawk",
        "vi" to "vim",
        "xz" to "xz-utils",
        "netcat" to "netcat-openbsd",
        "python3" to "python",
        "pip" to "python-pip",
        "pip3" to "python-pip",
        "node" to "nodejs",
        "npm" to "nodejs",
        "go" to "golang",
        "cargo" to "rust",
        "gcc" to "clang",
        "g++" to "clang",
        "cc" to "clang",
        "c++" to "clang",
        "cpp" to "clang",
        "pkg-config" to "pkgconf",
    )

    private val metaPackages = mapOf(
        "build-essential" to listOf("clang", "make", "binutils", "pkgconf"),
        "base-devel" to listOf("clang", "make", "binutils", "pkgconf", "autoconf", "automake", "libtool"),
        "gcc" to listOf("clang", "binutils"),
        "python" to listOf("python", "python-pip"),
        "python3" to listOf("python", "python-pip"),
        "tcc" to listOf("tcc", "ndk-sysroot"),
    )

    private val unsafeApplets = setOf(
        "su", "login", "init", "halt", "reboot", "mount", "umount", "insmod", "modprobe", "rmmod",
        "dpkg", "rpm", "passwd", "swapon", "swapoff", "chroot", "ping",
    )

    private fun canonical(name: String): String = aliases[name] ?: name

    fun getInstalledPackages(): List<String> = termux.getInstalledPackages()

    fun isPackageInstalled(name: String): Boolean = termux.isInstalled(canonical(name))

    fun describePackage(name: String): String? = highlighted[canonical(name)]

    suspend fun searchPackages(query: String): List<String> =
        (highlighted.keys.filter { it.contains(query, ignoreCase = true) } + termux.search(query))
            .distinct().sorted()

    suspend fun installPackage(name: String): TermuxRepository.InstallResult {
        val meta = metaPackages[name.lowercase()]
        if (!isInstalled && canonical(name) != "busybox") termux.install("busybox")
        val results = (meta ?: listOf(canonical(name))).map { termux.install(it) }
        ensureCompilerSymlinks()
        ensureApplets()
        return TermuxRepository.InstallResult(
            ok = results.all { it.ok },
            message = results.joinToString("\n") { it.message },
        )
    }

    private fun ensureCompilerSymlinks() {
        val bin = termux.binDir
        if (!File(bin, "clang").exists()) return
        val links = mapOf(
            "gcc" to "clang", "cc" to "clang",
            "g++" to "clang++", "c++" to "clang++", "cpp" to "clang",
        )
        for ((link, target) in links) {
            val f = File(bin, link)
            if (!f.exists() && File(bin, target).exists()) {
                runCatching { Os.symlink(target, f.absolutePath) }
            }
        }
    }

    fun removePackage(name: String): String = termux.remove(canonical(name))

    private fun ensureApplets() {
        if (!isInstalled) return
        val applets = runCatching {
            val process = ProcessBuilder(busyboxBinary.absolutePath, "--list")
                .also { it.environment().putAll(termux.getExecEnv()) }
                .start()
            process.inputStream.bufferedReader().readLines().also { process.waitFor() }
        }.getOrDefault(emptyList())
        if (applets.isEmpty()) return
        appletDir.mkdirs()
        for (applet in applets.map { it.trim() }.filter { it.isNotEmpty() && '/' !in it } - unsafeApplets) {
            val link = File(appletDir, applet)
            if (!link.exists()) runCatching { Os.symlink(busyboxBinary.absolutePath, link.absolutePath) }
        }
    }

    override fun environment(): Map<String, String> = termux.getExecEnv()

    override fun binPaths(): List<String> =
        termux.getBinPaths() + listOf(appletDir).filter { it.isDirectory }.map { it.absolutePath }

    override fun prelude(): String {
        if (!isTccInstalled) return PACKAGE_HINT
        val flags = tccFlags().joinToString(" ") { ShellSyntax.quote(it) }
        return "$PACKAGE_HINT\ntcc() { command tcc $flags \"\$@\"; }"
    }

    override suspend fun run(words: List<String>): SimpleShell.ShellResult {
        val args = words.drop(1).filterNot { it.startsWith("-") }
        val names = args.drop(1)
        fun result(ok: Boolean, text: String) = SimpleShell.ShellResult(if (ok) 0 else 1, text.trimEnd() + "\n")
        return when (args.firstOrNull()?.lowercase()) {
            "install", "add", "i" -> {
                if (names.isEmpty()) return result(false, "Usage: pkg install <package>...")
                val results = names.map { installPackage(it) }
                result(results.all { it.ok }, results.joinToString("\n") { it.message })
            }
            "remove", "uninstall", "purge" -> {
                if (names.isEmpty()) return result(false, "Usage: pkg remove <package>...")
                result(true, names.joinToString("\n") { removePackage(it) })
            }
            "list", "list-installed" ->
                result(true, getInstalledPackages().joinToString("\n").ifEmpty { "No packages installed" })
            "search", "find" -> {
                val query = names.firstOrNull() ?: return result(false, "Usage: pkg search <query>")
                val found = searchPackages(query).take(60)
                result(found.isNotEmpty(), found.joinToString("\n") { name ->
                    describePackage(name)?.let { "$name - $it" } ?: name
                }.ifEmpty { "No packages match '$query'" })
            }
            "info", "show" -> {
                val name = names.firstOrNull() ?: return result(false, "Usage: pkg info <package>")
                val state = if (isPackageInstalled(name)) "installed" else "not installed"
                result(true, "$name ($state)\n${describePackage(name).orEmpty()}")
            }
            "upgrade", "full-upgrade", "dist-upgrade" -> termux.upgrade().let { result(it.ok, it.message) }
            "update" -> termux.refreshIndex().let { ok ->
                result(ok, if (ok) "Package index updated" else "Could not fetch the package index")
            }
            else -> result(false, "Usage: pkg install|remove|list|search|info|update|upgrade [package]")
        }
    }

    private val isTccInstalled: Boolean get() = File(termux.binDir, "tcc").exists()

    private fun tccFlags(): List<String> {
        val p = termux.prefix.absolutePath
        return listOf(
            "-B", "$p/lib/tcc", "-L", "$p/lib/tcc",
            "-I", "$p/include",
            "-I", "$p/include/aarch64-linux-android",
            "-I", "$p/lib/tcc/include",
        )
    }

    private companion object {
        const val PACKAGE_HINT =
            "pkg() { echo 'Run pkg on its own line, outside if, loops and pipes' >&2; return 1; }\napt() { pkg; }"
    }
}
