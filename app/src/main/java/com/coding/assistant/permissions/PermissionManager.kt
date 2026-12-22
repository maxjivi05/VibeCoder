package com.coding.assistant.permissions

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.TimeUnit

data class PermissionStatus(
    val storageGranted: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val rootAvailable: Boolean = false,
) {
    val canAutoGrant: Boolean get() = !storageGranted && (shizukuAvailable || rootAvailable)
}

class PermissionManager(private val context: Context) {
    private val _status = MutableStateFlow(read())
    val status: StateFlow<PermissionStatus> = _status

    val runtimePermissions: Array<String> =
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    val usesSettingsPage: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun refresh() {
        _status.value = read()
    }

    private fun read() = PermissionStatus(
        storageGranted = hasStorage(),
        shizukuAvailable = usesSettingsPage && runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false),
        rootAvailable = usesSettingsPage && hasSu(),
    )

    private fun hasStorage(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else runtimePermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    private fun hasSu(): Boolean =
        System.getenv("PATH").orEmpty().split(':').any { it.isNotEmpty() && File(it, "su").exists() }

    @SuppressLint("InlinedApi")
    fun settingsIntents(): List<Intent> = listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    )

    suspend fun autoGrant(): Boolean {
        val current = _status.value
        if (current.shizukuAvailable) runCatching { grantWithShizuku() }
        if (!hasStorage() && current.rootAvailable) grantWithRoot()
        refresh()
        return _status.value.storageGranted
    }

    private suspend fun grantWithRoot() = withContext(Dispatchers.IO) {
        runCatching {
            val process = ProcessBuilder("su", "-c", GrantService.command(context.packageName).joinToString(" "))
                .redirectErrorStream(true).start()
            if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    private suspend fun requestShizuku(): Boolean {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
        val answer = CompletableDeferred<Boolean>()
        val listener = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == REQUEST_CODE) answer.complete(result == PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addRequestPermissionResultListener(listener)
        return try {
            Shizuku.requestPermission(REQUEST_CODE)
            withTimeoutOrNull(60_000) { answer.await() } ?: false
        } finally {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
    }

    private suspend fun grantWithShizuku() {
        if (!requestShizuku()) return
        val binder = CompletableDeferred<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) { binder.complete(service) }
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, GrantService::class.java.name))
            .daemon(false).processNameSuffix("grant").version(1)
        Shizuku.bindUserService(args, connection)
        try {
            val service = withTimeoutOrNull(15_000) { binder.await() } ?: return
            withContext(Dispatchers.IO) { callGrant(service) }
        } finally {
            Shizuku.unbindUserService(args, connection, true)
        }
    }

    private fun callGrant(service: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeString(context.packageName)
            service.transact(GrantService.GRANT, data, reply, 0)
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private companion object {
        const val REQUEST_CODE = 41
    }
}
