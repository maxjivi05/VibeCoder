package com.coding.assistant.workspace

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns

object StoragePaths {
    fun nameOf(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()

    const val IMPORTS = "imports"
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
