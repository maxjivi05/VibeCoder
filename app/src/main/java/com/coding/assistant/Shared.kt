package com.coding.assistant

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Parcelable

data class Shared(val files: List<Uri>, val text: String) {
    companion object {
        private const val MOST_FILES = 10
        private const val MOST_TEXT = 100_000

        fun of(intent: Intent, ownPackage: String): Shared? {
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            val streams: List<Parcelable?> = when (intent.action) {
                Intent.ACTION_SEND -> listOf(intent.getParcelableExtra(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM).orEmpty()
                else -> return null
            }
            val files = streams.filterIsInstance<Uri>().filter {
                it.scheme == ContentResolver.SCHEME_CONTENT && it.authority.orEmpty().let { from -> from != ownPackage && !from.startsWith("$ownPackage.") }
            }.take(MOST_FILES)
            val text = if (files.isEmpty()) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().take(MOST_TEXT) else ""
            return Shared(files, text).takeIf { files.isNotEmpty() || text.isNotBlank() }
        }
    }
}
