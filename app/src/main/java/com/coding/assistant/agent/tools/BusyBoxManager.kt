package com.coding.assistant.agent.tools

import android.content.Context
import android.system.Os
import java.io.File

/**
 * Package + shell-tool backend for the agent.
 *
 * All packages — BusyBox, coreutils, and real interpreters (nodejs, python, git, …) —
 * are installed from the Termux apt repository via [TermuxRepository]. Termux binaries
 * are compiled against Android's bionic libc, so they actually run on-device when
 * launched through the dynamic linker with the package prefix on LD_LIBRARY_PATH
 * (see [SimpleShell.execArgv] / [getExecEnv]).
 *
 * BusyBox is a single ~1 MB binary that provides ~300 coreutils/findutils/net applets.
 * It ships no per-applet symlinks, so applets are invoked as `busybox <applet>` — the
 * dispatch is handled in [SimpleShell] using [isBusyboxApplet] / [busyboxBinary].
 */
class BusyBoxManager(context: Context) {

    /** The Termux apt repository — the single source of installable packages. */
    val termux = TermuxRepository(context)

    /** BusyBox lives in the Termux prefix once installed (pool/main/b/busybox). */
    val busyboxBinary: File get() = File(termux.binDir, "busybox")

    val isInstalled: Boolean get() = busyboxBinary.exists()

    /** Short curated highlights; the full catalog is reachable via `pkg search`. */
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

    /** Package names that map to a differently-named Termux package. */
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
        // Termux ships clang; gcc/cc/g++ are provided via symlinks after install.
        "gcc" to "clang",
        "g++" to "clang",
        "cc" to "clang",
        "c++" to "clang",
        "cpp" to "clang",
        "pkg-config" to "pkgconf",
    )

    /** Meta-packages that expand to a full set (a full build toolchain, etc.). */
    private val metaPackages = mapOf(
        "build-essential" to listOf("clang", "make", "binutils", "pkgconf"),
        "base-devel" to listOf("clang", "make", "binutils", "pkgconf", "autoconf", "automake", "libtool"),
        "gcc" to listOf("clang", "binutils"),
        // Termux's `python` bundles pip; ours needs python-pip pulled alongside so `pip`
        // works out of the box (many build/setup scripts call `pip install ...`).
        "python" to listOf("python", "python-pip"),
        "python3" to listOf("python", "python-pip"),
        // TCC needs the NDK system headers (stdio.h etc.), which it doesn't declare as a
        // dependency — pull ndk-sysroot so `tcc -run file.c` works right after install.
        "tcc" to listOf("tcc", "ndk-sysroot"),
    )

    private fun canonical(name: String): String = aliases[name] ?: name

    // BusyBox applet names — used to dispatch `busybox <applet>` for commands that
    // aren't provided by a dedicated installed package.
    private val busyboxApplets: Set<String> = setOf(
        "[", "[[", "acpid", "adjtimex", "ar", "arch", "arp", "arping", "ash", "awk",
        "basename", "bc", "blkdiscard", "blkid", "blockdev", "brctl", "bunzip2", "bzcat",
        "bzip2", "cal", "cat", "chattr", "chgrp", "chmod", "chown", "chroot", "chrt",
        "chvt", "cksum", "clear", "cmp", "comm", "cp", "cpio", "crc32", "crond", "crontab",
        "cut", "date", "dc", "dd", "deallocvt", "depmod", "devmem", "df", "diff", "dirname",
        "dmesg", "dnsdomainname", "dos2unix", "dpkg", "du", "dumpkmap", "dumpleases",
        "echo", "ed", "egrep", "eject", "env", "expand", "expr", "factor", "fallocate",
        "false", "fatattr", "fbset", "fbsplash", "fdflush", "fdformat", "fdisk", "fgconsole",
        "fgrep", "find", "findfs", "flock", "fold", "free", "freeramdisk", "fsck",
        "fsfreeze", "fstrim", "fsync", "ftpget", "ftpput", "fuser", "getopt", "grep",
        "groups", "gunzip", "gzip", "halt", "hd", "hdparm", "head", "hexdump", "hostname",
        "httpd", "hush", "hwclock", "id", "ifconfig", "ifdown", "ifplugd", "ifup", "inetd",
        "init", "insmod", "install", "ionice", "iostat", "ip", "kill", "killall", "klogd",
        "last", "less", "link", "ln", "logger", "login", "logname", "losetup", "ls", "lsattr",
        "lsmod", "lsof", "lspci", "lsusb", "lzcat", "lzma", "lzop", "makedevs", "md5sum",
        "mdev", "mesg", "microcom", "mkdir", "mkdosfs", "mke2fs", "mkfifo", "mknod",
        "mkpasswd", "mkswap", "mktemp", "modinfo", "modprobe", "more", "mount", "mountpoint",
        "mpstat", "mv", "nameif", "nc", "netstat", "nice", "nl", "nmeter", "nohup",
        "nologin", "nproc", "nsenter", "nslookup", "od", "openvt", "partprobe",
        "passwd", "paste", "patch", "pgrep", "pidof", "ping", "pkill", "pmap",
        "printenv", "printf", "ps", "pstree", "pwd", "rdate", "readlink", "realpath",
        "reboot", "renice", "reset", "rev", "rm", "rmdir", "rmmod", "route", "rpm",
        "run-parts", "sed", "seq", "setsid", "sh", "sha1sum", "sha256sum", "sha512sum",
        "shred", "shuf", "sleep", "sort", "split", "ssl_client", "stat", "strings", "stty",
        "su", "sum", "swapoff", "swapon", "sync", "sysctl", "syslogd", "tac", "tail",
        "tar", "taskset", "tee", "telnet", "test", "tftp", "time", "timeout", "top",
        "touch", "tr", "traceroute", "tree", "true", "truncate", "tty", "tune2fs",
        "umount", "uname", "uncompress", "unexpand", "uniq", "unix2dos", "unlink", "unlzma",
        "unlzop", "unshare", "unxz", "unzip", "uptime", "users", "usleep", "uudecode",
        "uuencode", "vconfig", "vi", "watch", "wc", "wget", "which", "who", "whoami",
        "xargs", "xxd", "xz", "xzcat", "yes", "zcat",
    )

    fun getAvailablePackages(): List<String> = highlighted.keys.sorted()

    fun getInstalledPackages(): List<String> = termux.getInstalledPackages()

    fun isPackageInstalled(name: String): Boolean = termux.isInstalled(canonical(name))

    fun describePackage(name: String): String? = highlighted[canonical(name)]

    /** Search both the curated highlights and the live Termux repository index. */
    suspend fun searchPackages(query: String): List<String> =
        (highlighted.keys.filter { it.contains(query, ignoreCase = true) } + termux.search(query))
            .distinct().sorted()

    suspend fun installPackage(name: String): String {
        val meta = metaPackages[name.lowercase()]
        val result = if (meta != null) {
            buildString { for (p in meta) { appendLine(termux.install(p)) } }.trim()
        } else {
            termux.install(canonical(name))
        }
        // Make gcc/cc/g++ available for build systems that expect them.
        ensureCompilerSymlinks()
        return result
    }

    /** After clang installs, symlink gcc/cc/g++/c++/cpp → clang so Makefiles find them. */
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

    /** Idempotently ensure BusyBox is installed (used for lazy applet provisioning). */
    suspend fun ensureInstalled(): String =
        if (isInstalled) "busybox already installed" else termux.install("busybox")

    /** Whether a command should be dispatched as `busybox <cmd>` (BusyBox installed). */
    fun isBusyboxApplet(command: String): Boolean = isInstalled && command in busyboxApplets

    /** Whether a command name is a BusyBox applet regardless of install state. */
    fun isKnownApplet(command: String): Boolean = command in busyboxApplets

    /** Program search paths contributed by installed packages (Termux $PREFIX/bin). */
    fun getBinPaths(): List<String> = termux.getBinPaths()

    /** True if a resolved program path is one we manage (and must exec via the linker). */
    fun ownsManagedPath(path: String): Boolean = termux.ownsPath(path)

    /** Environment needed for installed binaries to find their libraries/helpers. */
    fun getExecEnv(): Map<String, String> = termux.getExecEnv()

    /** Ensure the exec runtime shim (termux-exec) is installed so binaries can spawn children. */
    suspend fun ensureRuntime(): String = termux.ensureRuntime()

    /** LD_PRELOAD shim path that lets managed binaries exec children on Android 10+. */
    fun getLdPreload(): String? = termux.getLdPreload()

    /** PIE launcher (in the native lib dir) used to exec managed binaries via termux-exec. */
    fun getLauncher(): String? = termux.getLauncher()

    /** True if TCC (the in-process C compiler) is installed. */
    val isTccInstalled: Boolean get() = File(termux.binDir, "tcc").exists()

    /**
     * Flags auto-injected into `tcc` invocations so it finds its runtime (-B/-L) and the
     * system + arch + intrinsic headers (-I) despite the Termux prefix being hardcoded to
     * com.termux. This is what makes `tcc -run file.c` compile AND run in-process on-device
     * (no cc1/ld children, no output-file exec — sidesteps the Android W^X restriction).
     */
    fun tccFlags(): List<String> {
        val p = termux.prefix.absolutePath
        return listOf(
            "-B", "$p/lib/tcc", "-L", "$p/lib/tcc",
            "-I", "$p/include",
            "-I", "$p/include/aarch64-linux-android",
            "-I", "$p/lib/tcc/include",
        )
    }
}
