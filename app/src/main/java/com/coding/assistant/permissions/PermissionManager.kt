package com.coding.assistant.permissions

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import rikka.shizuku.Shizuku
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class PermissionManager(private val context: Context) {

    private val _status = MutableStateFlow(PermissionStatus())
    val status: StateFlow<PermissionStatus> = _status

    init {
        checkCurrentState()
    }

    private fun checkCurrentState() {
        val hasFullAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true // pre-R devices
        }

        val shizukuAvailable = try {
            Shizuku.pingBinder() && Shizuku.getVersion() >= 11
        } catch (_: Exception) {
            false
        }

        val hasRoot = checkRootAccess()

        _status.value = _status.value.copy(
            storageState = when {
                hasFullAccess -> StoragePermissionState.GRANTED
                shizukuAvailable -> StoragePermissionState.USING_SHIZUKU
                hasRoot -> StoragePermissionState.DENIED // root not auto-used
                else -> StoragePermissionState.DENIED
            },
            shizukuAvailable = shizukuAvailable,
            rootAvailable = hasRoot,
        )
    }

    private fun checkRootAccess(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val reader = process.inputStream.bufferedReader()
            val line = reader.readLine()
            process.waitFor()
            line != null && line.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    fun requestAcceptTier(launcher: ActivityResultLauncher<Intent>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
            }
            launcher.launch(intent)
        }
        _status.value = _status.value.copy(activeTier = PermissionTier.ACCEPT)
    }

    suspend fun requestAutoTier(): Boolean {
        _status.value = _status.value.copy(activeTier = PermissionTier.AUTO)

        return try {
            if (!_status.value.shizukuAvailable) {
                return false
            }

            // Request Shizuku permission
            Shizuku.requestPermission(0)

            // If Shizuku is granted, use it to run pm grant
            if (Shizuku.checkSelfPermission() == 0) {
                val cmd = "pm grant ${context.packageName} android.permission.MANAGE_EXTERNAL_STORAGE"
                try {
                    val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
                    process.waitFor()
                } catch (_: Exception) {}
                _status.value = _status.value.copy(
                    storageState = StoragePermissionState.USING_SHIZUKU,
                )
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun enableBypassMode() {
        _status.value = PermissionStatus(
            storageState = StoragePermissionState.BYPASS_SANDBOX,
            activeTier = PermissionTier.BYPASS,
            sandboxMode = true,
        )
    }

    fun getSandboxDir(): java.io.File {
        return context.filesDir
    }

    fun onPermissionResult(granted: Boolean) {
        _status.value = _status.value.copy(
            storageState = if (granted) StoragePermissionState.GRANTED
                           else StoragePermissionState.DENIED
        )
    }
}
