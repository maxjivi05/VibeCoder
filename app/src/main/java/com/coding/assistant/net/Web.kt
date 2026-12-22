package com.coding.assistant.net

import com.coding.assistant.workspace.GitHubAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class Web(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build(),
) {
    data class Page(val code: Int, val url: String, val type: String, val body: String, val truncated: Boolean)

    suspend fun fetch(
        url: String,
        accept: String = "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5",
        agent: String = AGENT,
        bearer: String? = null,
        jsonBody: String? = null,
        maxBytes: Int = MAX_BYTES,
    ): Page = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", agent)
            .header("Accept", accept)
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply {
                if (!bearer.isNullOrBlank() && GitHubAuth.isGitHub(url)) header("Authorization", "Bearer $bearer")
                jsonBody?.let { post(it.toRequestBody(JSON)) }
            }
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body ?: throw IOException("Empty reply from $url")
            val type = body.contentType()?.toString().orEmpty()
            val source = body.source()
            source.request(maxBytes.toLong() + 1)
            val truncated = source.buffer.size > maxBytes
            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, maxBytes.toLong()))
            val charset = body.contentType()?.charset() ?: Charsets.UTF_8
            Page(response.code, response.request.url.toString(), type, String(bytes, charset), truncated)
        }
    }

    companion object {
        const val AGENT = "VibeCoder/1.0"
        private const val MAX_BYTES = 3 * 1024 * 1024
        private val JSON = "application/json".toMediaType()
        val json = Json { ignoreUnknownKeys = true }
    }
}
