package com.coding.assistant.permissions

enum class PermissionTier {
    ACCEPT,
    AUTO,
    BYPASS,
}

enum class StoragePermissionState {
    UNKNOWN,
    GRANTED,
    DENIED,
    USING_SHIZUKU,
    BYPASS_SANDBOX,
}

data class PermissionStatus(
    val storageState: StoragePermissionState = StoragePermissionState.UNKNOWN,
    val activeTier: PermissionTier = PermissionTier.ACCEPT,
    val shizukuAvailable: Boolean = false,
    val rootAvailable: Boolean = false,
    val sandboxMode: Boolean = false,
) {
    val canAccessGlobalStorage: Boolean
        get() = storageState == StoragePermissionState.GRANTED ||
                storageState == StoragePermissionState.USING_SHIZUKU

    val restrictedToSandbox: Boolean
        get() = storageState == StoragePermissionState.BYPASS_SANDBOX

    val description: String
        get() = when (storageState) {
            StoragePermissionState.UNKNOWN -> "Permission not requested"
            StoragePermissionState.GRANTED -> "Full storage access granted (Accept tier)"
            StoragePermissionState.DENIED -> "Storage access denied"
            StoragePermissionState.USING_SHIZUKU -> "Auto-granted via Shizuku (Auto tier)"
            StoragePermissionState.BYPASS_SANDBOX -> "Sandbox mode (Bypass tier)"
        }
}
