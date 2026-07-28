package com.coding.assistant

import android.content.Context

class BypassController(private val context: Context) {

    companion object {
        private const val SANDBOX_ROOT = "VibeCoderWorkspace"
    }

    val sandboxPath: java.io.File
        get() = java.io.File(context.filesDir, SANDBOX_ROOT)

    fun ensureSandbox(): java.io.File {
        val dir = sandboxPath
        if (!dir.exists()) dir.mkdirs()
        val nomedia = java.io.File(dir, ".nomedia")
        if (!nomedia.exists()) nomedia.createNewFile()
        return dir
    }

    fun isInSandbox(path: String): Boolean {
        return path.startsWith(sandboxPath.absolutePath)
    }

    fun resolvePath(filePath: String): String {
        return if (filePath.startsWith("/")) {
            // Absolute path — map into sandbox if bypass mode
            sandboxPath.absolutePath + filePath
        } else {
            // Relative — already inside sandbox
            java.io.File(sandboxPath, filePath).absolutePath
        }
    }

    fun sandboxSizeBytes(): Long {
        return sandboxPath.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }
}
