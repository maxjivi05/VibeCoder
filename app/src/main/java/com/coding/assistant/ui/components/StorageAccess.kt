package com.coding.assistant.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import com.coding.assistant.permissions.PermissionManager

@Composable
fun rememberStorageRequest(manager: PermissionManager, onResult: (Boolean) -> Unit): () -> Unit {
    fun report() {
        manager.refresh()
        onResult(manager.status.value.storageGranted)
    }
    val page = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { report() }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { report() }
    return {
        if (manager.usesSettingsPage) manager.settingsIntents().any { runCatching { page.launch(it) }.isSuccess }
        else runtime.launch(manager.runtimePermissions)
    }
}
