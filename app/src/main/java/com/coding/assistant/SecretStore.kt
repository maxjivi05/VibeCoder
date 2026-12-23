package com.coding.assistant

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecretStore(context: Context, private val name: String) {
    private val appContext = context.applicationContext

    private val prefs: SharedPreferences? by lazy {
        runCatching { open() }.recoverCatching { error ->
            Log.w("SecretStore", "$name is unreadable, starting it again", error)
            appContext.deleteSharedPreferences(name)
            open()
        }.getOrNull()
    }

    private fun open(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            appContext,
            name,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    operator fun get(key: String): String? =
        runCatching { prefs?.getString(key, null) }.getOrNull()?.takeIf { it.isNotBlank() }

    operator fun set(key: String, value: String?) {
        val editor = prefs?.edit() ?: return
        if (value.isNullOrBlank()) editor.remove(key) else editor.putString(key, value.trim())
        editor.apply()
    }
}
