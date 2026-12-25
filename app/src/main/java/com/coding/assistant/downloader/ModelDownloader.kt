package com.coding.assistant.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ModelDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
) {
    class NotEnoughStorage(val neededBytes: Long) : IOException("Not enough storage")

    class Rejected(message: String) : IOException(message)

    data class Remote(val size: Long, val sha256: String?)

    private val headClient = client.newBuilder().followRedirects(false).build()

    private fun refusal(code: Int): IOException {
        val message = "The server answered HTTP $code"
        return if (code in 400..499 && code != 408 && code != 429) Rejected(message) else IOException(message)
    }

    suspend fun downloadWithRetries(
        url: String,
        target: File,
        onProgress: (bytes: Long, total: Long) -> Unit,
        onVerify: () -> Unit,
        known: Remote? = null,
    ) {
        var failures = 0
        var reached = 0L
        while (true) {
            try {
                return download(url, target, onProgress, onVerify, known)
            } catch (e: NotEnoughStorage) {
                throw e
            } catch (e: Rejected) {
                throw e
            } catch (e: IOException) {
                val saved = File(target.path + ".part").length()
                failures = if (saved > reached) 1 else failures + 1
                reached = maxOf(reached, saved)
                if (failures > MAX_RETRIES) throw e
                delay(RETRY_DELAY_MS shl failures)
            }
        }
    }

    private suspend fun download(
        url: String,
        target: File,
        onProgress: (bytes: Long, total: Long) -> Unit,
        onVerify: () -> Unit,
        known: Remote?,
    ) = withContext(Dispatchers.IO) {
        val remote = known ?: describe(url)
        val part = File(target.path + ".part")
        if (remote.size > 0 && part.length() > remote.size) part.delete()
        val needed = remote.size - part.length()
        if (needed > (target.absoluteFile.parentFile?.usableSpace ?: Long.MAX_VALUE)) throw NotEnoughStorage(needed)
        if (remote.size <= 0 || part.length() < remote.size) fetch(url, part, remote.size, onProgress)
        if (remote.size > 0 && part.length() != remote.size) {
            throw IOException("The download stopped early (${part.length()} of ${remote.size} bytes)")
        }
        if (remote.sha256 != null) {
            onVerify()
            if (!sha256(part).equals(remote.sha256, ignoreCase = true)) {
                part.delete()
                throw Rejected("The file is damaged and was removed; download it again")
            }
        }
        if (!part.renameTo(target)) throw IOException("Could not save ${target.name}")
    }

    private fun describe(url: String): Remote {
        headClient.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
            if (response.code >= 400) throw refusal(response.code)
            val size = response.header("x-linked-size")?.toLongOrNull()
                ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { response.isSuccessful } ?: 0L
            val hash = response.header("x-linked-etag")?.trim('"')?.takeIf { sha256Pattern.matches(it) }
            return Remote(size, hash)
        }
    }

    private suspend fun fetch(url: String, part: File, total: Long, onProgress: (Long, Long) -> Unit) = coroutineScope {
        val offset = part.length()
        val request = Request.Builder().url(url).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
        val call = client.newCall(request)
        val hook = launch(Dispatchers.Default) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw refusal(response.code)
                val body = response.body ?: throw IOException("Empty reply")
                var written = if (response.code == 206) offset else 0L
                RandomAccessFile(part, "rw").use { file ->
                    file.setLength(written)
                    file.seek(written)
                    val buffer = ByteArray(256 * 1024)
                    val input = body.byteStream()
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n == -1) break
                        file.write(buffer, 0, n)
                        written += n
                        onProgress(written, total)
                    }
                }
            }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            hook.cancel()
        }
    }

    private suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_RETRIES = 5
        const val RETRY_DELAY_MS = 1_000L
        val sha256Pattern = Regex("[0-9a-fA-F]{64}")
    }
}
