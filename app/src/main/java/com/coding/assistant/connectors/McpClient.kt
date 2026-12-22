package com.coding.assistant.connectors

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnly: Boolean,
)

class McpClient(
    private val url: String,
    private val token: String?,
    private val http: OkHttpClient = defaultHttp,
) {
    private val ids = AtomicLong()
    private val setup = Mutex()
    private var sessionId: String? = null
    private var protocol: String = PROTOCOL
    private var ready = false

    suspend fun listTools(): List<McpTool> {
        val tools = ArrayList<McpTool>()
        var cursor: String? = null
        do {
            val result = request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            result["tools"]?.jsonArray.orEmpty().forEach { tools += parseTool(it.jsonObject) }
            cursor = result["nextCursor"]?.jsonPrimitive?.contentOrNull
        } while (cursor != null && tools.size < MAX_TOOLS)
        return tools
    }

    suspend fun callTool(name: String, arguments: JsonObject): Result<String> {
        val result = request("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
        val text = result["content"]?.jsonArray.orEmpty().joinToString("\n") { describe(it.jsonObject) }
            .ifBlank { result["structuredContent"]?.toString().orEmpty() }
        val failed = result["isError"]?.jsonPrimitive?.contentOrNull == "true"
        return if (failed) Result.failure(IOException(text.ifBlank { "the tool reported an error" }))
        else Result.success(text.ifBlank { "(no output)" })
    }

    private fun parseTool(tool: JsonObject) = McpTool(
        name = tool["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        description = tool["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        inputSchema = tool["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
        readOnly = ((tool["annotations"] as? JsonObject)?.get("readOnlyHint") as? JsonPrimitive)?.content == "true",
    )

    private fun describe(content: JsonObject): String =
        when (val type = content["type"]?.jsonPrimitive?.contentOrNull) {
            "text" -> content["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "resource" -> (content["resource"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
            "resource_link" -> content["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
            else -> "[$type content not shown]"
        }

    private suspend fun request(method: String, params: JsonObject): JsonObject {
        connect()
        return try {
            send(method, params)
        } catch (_: SessionExpired) {
            setup.withLock { ready = false; sessionId = null }
            connect()
            send(method, params)
        }
    }

    private suspend fun connect() = setup.withLock {
        if (ready) return@withLock
        val result = send("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "VibeCoder")
                put("version", "1.0")
            }
        })
        protocol = result["protocolVersion"]?.jsonPrimitive?.contentOrNull ?: PROTOCOL
        post(buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/initialized")
        }) { }
        ready = true
    }

    private suspend fun send(method: String, params: JsonObject): JsonObject {
        val id = ids.incrementAndGet()
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val reply = post(message) { response ->
            response.header("Mcp-Session-Id")?.let { sessionId = it }
            readReply(response, id)
        } ?: throw IOException("the server sent no reply to $method")
        (reply["error"] as? JsonObject)?.let { error ->
            throw IOException(error["message"]?.jsonPrimitive?.contentOrNull ?: "unknown server error")
        }
        return reply["result"] as? JsonObject ?: throw IOException("the server sent an invalid reply")
    }

    private suspend fun <T> post(message: JsonObject, read: (Response) -> T): T = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocol)
            .apply {
                sessionId?.let { header("Mcp-Session-Id", it) }
                token?.let { header("Authorization", "Bearer $it") }
            }
            .post(message.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            when {
                response.code == 404 && sessionId != null -> throw SessionExpired()
                response.code == 401 || response.code == 403 ->
                    throw IOException("the server refused access (HTTP ${response.code}); check the token")
                !response.isSuccessful -> throw IOException("the server answered HTTP ${response.code}")
            }
            read(response)
        }
    }

    private fun readReply(response: Response, id: Long): JsonObject? {
        val source = response.body?.source() ?: return null
        if (response.header("Content-Type").orEmpty().startsWith("text/event-stream")) {
            val data = StringBuilder()
            var total = 0
            while (true) {
                val line = source.readUtf8Line()
                if (line != null && line.startsWith("data:")) {
                    data.append(line.removePrefix("data:").trimStart()).append('\n')
                    total += line.length
                    if (total > MAX_REPLY) throw IOException("the reply is too large")
                } else if (line.isNullOrEmpty()) {
                    matching(data.toString(), id)?.let { return it }
                    data.clear()
                    if (line == null) return null
                }
            }
        }
        source.request(MAX_REPLY + 1L)
        if (source.buffer.size > MAX_REPLY) throw IOException("the reply is too large")
        return matching(source.readUtf8(), id)
    }

    private fun matching(text: String, id: Long): JsonObject? {
        if (text.isBlank()) return null
        val element: JsonElement = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
        val candidates = if (element is JsonArray) element else listOf(element)
        return candidates.filterIsInstance<JsonObject>().firstOrNull {
            (it["id"] as? JsonPrimitive)?.content == id.toString() && ("result" in it || "error" in it)
        }
    }

    private class SessionExpired : IOException("session expired")

    companion object {
        private const val PROTOCOL = "2025-06-18"
        private const val MAX_TOOLS = 200
        private const val MAX_REPLY = 2 * 1024 * 1024
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
        private val defaultHttp by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
        }
    }
}
