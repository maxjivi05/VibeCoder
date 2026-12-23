package com.coding.assistant.workspace

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract

object StoragePaths {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    fun fromTreeUri(uri: Uri): String? {
        if (uri.authority != EXTERNAL_STORAGE) return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        return fromDocumentId(id, Environment.getExternalStorageDirectory().absolutePath)
    }

    fun fromDocumentId(id: String, primary: String): String? {
        val volume = id.substringBefore(':', "")
        val relative = id.substringAfter(':', "").trim('/')
        val base = when {
            volume.isEmpty() -> return null
            volume == "primary" -> primary
            volume == "home" -> "$primary/Documents"
            else -> "/storage/$volume"
        }
        return if (relative.isEmpty()) base else "$base/$relative"
    }
}
