package com.coding.assistant.agent.tools

import android.content.Context
import android.system.Os
import java.io.File

class BusyBoxManager(context: Context) {
    val termux = TermuxRepository(context)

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

    private fun canonical(name: String): String = aliases[name] ?: name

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
        ensureCompilerSymlinks()
        return result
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

    suspend fun ensureInstalled(): String =
        if (isInstalled) "busybox already installed" else termux.install("busybox")

    fun isBusyboxApplet(command: String): Boolean = isInstalled && command in busyboxApplets

    fun isKnownApplet(command: String): Boolean = command in busyboxApplets

    fun getBinPaths(): List<String> = termux.getBinPaths()

    fun ownsManagedPath(path: String): Boolean = termux.ownsPath(path)

    fun getExecEnv(): Map<String, String> = termux.getExecEnv()

    suspend fun ensureRuntime(): String = termux.ensureRuntime()

    fun getLdPreload(): String? = termux.getLdPreload()

    fun getLauncher(): String? = termux.getLauncher()

    val isTccInstalled: Boolean get() = File(termux.binDir, "tcc").exists()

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
