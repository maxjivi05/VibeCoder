package com.coding.assistant.connectors

import com.coding.assistant.net.read
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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
    val builtIn: Boolean = false,
)

class McpClient(
    private val url: String,
    private val http: OkHttpClient = defaultHttp,
    private val token: suspend (refused: String?) -> String? = { null },
) {
    private val ids = AtomicLong()
    private val setup = Mutex()
    private var sessionId: String? = null
    private var protocol: String = PROTOCOL
    private var ready = false
    private var stateless = false
    private var hasTools = true
    private var hasResources = false
    private var hasPrompts = false

    suspend fun listTools(): List<McpTool> {
        connect()
        val tools = if (hasTools) list("tools").map(::parseTool) else emptyList()
        return tools + builtIn.filter { tool ->
            tools.none { it.name == tool.name } && if (tool.name == GET_PROMPT || tool.name == LIST_PROMPTS) hasPrompts else hasResources
        }
    }

    private suspend fun list(kind: String): List<JsonObject> {
        val found = ArrayList<JsonObject>()
        var cursor: String? = null
        do {
            val result = request("$kind/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            found += result[kind]?.jsonArray.orEmpty().filterIsInstance<JsonObject>()
            cursor = result["nextCursor"]?.jsonPrimitive?.contentOrNull
        } while (cursor != null && found.size < MAX_TOOLS)
        return found
    }

    suspend fun callBuiltIn(name: String, arguments: JsonObject): String = when (name) {
        LIST_RESOURCES -> list("resources").joinToString("\n") { "- ${it.text("uri")}: ${it.text("title") ?: it.text("name")}" }
        READ_RESOURCE -> request("resources/read", buildJsonObject { put("uri", arguments.text("uri").orEmpty()) })["contents"]
            ?.jsonArray.orEmpty().filterIsInstance<JsonObject>().joinToString("\n") { it.text("text") ?: "[${it.text("mimeType")} content not shown]" }
        LIST_PROMPTS -> list("prompts").joinToString("\n") { prompt ->
            val inputs = prompt["arguments"]?.jsonArray.orEmpty().filterIsInstance<JsonObject>().joinToString { it.text("name").orEmpty() }
            "- ${prompt.text("name")}($inputs): ${prompt.text("description").orEmpty()}"
        }
        else -> request("prompts/get", buildJsonObject {
            put("name", arguments.text("name").orEmpty())
            put("arguments", arguments["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
        })["messages"]?.jsonArray.orEmpty().filterIsInstance<JsonObject>()
            .joinToString("\n") { message -> (message["content"] as? JsonObject)?.let(::describe).orEmpty() }
    }.ifBlank { "(nothing)" }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    suspend fun callTool(name: String, arguments: JsonObject): Result<String> {
        if (builtIn.any { it.name == name } && listTools().any { it.name == name && it.builtIn }) return Result.success(callBuiltIn(name, arguments))
        val result = request("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
        if (result.text("resultType") == "input_required") return Result.failure(IOException("the tool needs an answer from the user that this app cannot pass on"))
        val text = result["content"]?.jsonArray.orEmpty().joinToString("\n") { describe(it.jsonObject) }
            .ifBlank { result["structuredContent"]?.toString().orEmpty() }
        val failed = result["isError"]?.jsonPrimitive?.contentOrNull == "true"
        return if (failed) Result.failure(Failed(text.ifBlank { "the tool reported an error" }))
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
        val result = try {
            initialize()
        } catch (e: Unsupported) {
            stateless = true
            protocol = STATELESS_PROTOCOL
            runCatching { send("server/discover", JsonObject(emptyMap())) }.getOrElse { throw e }
        }
        (result["capabilities"] as? JsonObject)?.let {
            hasTools = "tools" in it
            hasResources = "resources" in it
            hasPrompts = "prompts" in it
        }
        ready = true
    }

    private suspend fun initialize(): JsonObject {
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
        return result
    }

    private suspend fun send(method: String, params: JsonObject): JsonObject {
        val id = ids.incrementAndGet()
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", if (stateless) JsonObject(params + ("_meta" to identity)) else params)
        }
        val reply = post(message) { response ->
            response.header("Mcp-Session-Id")?.let { sessionId = it }
            readReply(response, id)
        } ?: throw IOException("the server sent no reply to $method")
        (reply["error"] as? JsonObject)?.let { error ->
            if (method == "initialize" && error["code"]?.jsonPrimitive?.contentOrNull in unsupportedCodes) throw Unsupported()
            throw Failed(error["message"]?.jsonPrimitive?.contentOrNull ?: "unknown server error")
        }
        return reply["result"] as? JsonObject ?: throw IOException("the server sent an invalid reply")
    }

    private suspend fun <T> post(message: JsonObject, handle: (Response) -> T): T {
        val access = token(null)
        return try {
            post(message, access, handle)
        } catch (e: Refused) {
            val renewed = if (access == null) null else token(access)
            if (renewed == null || renewed == access) throw e
            post(message, renewed, handle)
        }
    }

    private suspend fun <T> post(message: JsonObject, access: String?, handle: (Response) -> T): T {
        val method = message.text("method").orEmpty()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocol)
            .apply {
                sessionId?.let { header("Mcp-Session-Id", it) }
                access?.let { header("Authorization", "Bearer $it") }
                if (stateless) {
                    header("Mcp-Method", method)
                    (message["params"] as? JsonObject)?.let { it.text("name") ?: it.text("uri") }
                        ?.takeIf { name -> name.all { it in ' '..'~' } }?.let { header("Mcp-Name", it) }
                }
            }
            .post(message.toString().toRequestBody(JSON))
            .build()
        return http.newCall(request).read { response ->
            when {
                response.code == 404 && sessionId != null -> throw SessionExpired()
                response.code == 401 -> throw Refused("the server refused access; sign in again or check the token")
                response.code == 403 -> throw IOException("this account is not allowed to do that (HTTP 403)")
                method == "initialize" && response.code in listOf(400, 404, 405, 406, 415) -> throw Unsupported()
                !response.isSuccessful -> throw IOException("the server answered HTTP ${response.code}")
            }
            handle(response)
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
    private class Unsupported : IOException("the server does not support this version of MCP")
    class Refused(message: String) : IOException(message)
    class Failed(message: String) : IOException(message)

    companion object {
        private const val PROTOCOL = "2025-11-25"
        private const val STATELESS_PROTOCOL = "2026-07-28"
        private const val LIST_RESOURCES = "list_resources"
        private const val READ_RESOURCE = "read_resource"
        private const val LIST_PROMPTS = "list_prompts"
        private const val GET_PROMPT = "get_prompt"
        private val unsupportedCodes = listOf("-32601", "-32600", "-32602", "-32022", "-32004")
        private val identity = buildJsonObject {
            put("io.modelcontextprotocol/protocolVersion", STATELESS_PROTOCOL)
            putJsonObject("io.modelcontextprotocol/clientInfo") {
                put("name", "VibeCoder")
                put("version", "1.0")
            }
            putJsonObject("io.modelcontextprotocol/clientCapabilities") {}
        }

        private fun builtIn(name: String, description: String, vararg inputs: Pair<String, String>) = McpTool(
            name, description,
            buildJsonObject {
                putJsonObject("properties") { inputs.forEach { (key, type) -> putJsonObject(key) { put("type", type) } } }
                putJsonArray("required") { inputs.filter { it.second == "string" }.forEach { add(it.first) } }
            },
            readOnly = true, builtIn = true,
        )

        private val builtIn = listOf(
            builtIn(LIST_RESOURCES, "List the documents this service offers"),
            builtIn(READ_RESOURCE, "Read one of those documents", "uri" to "string"),
            builtIn(LIST_PROMPTS, "List the ready-made instructions this service offers"),
            builtIn(GET_PROMPT, "Get one of those instructions", "name" to "string", "arguments" to "object"),
        )
        private const val MAX_TOOLS = 200
        private const val MAX_REPLY = 2 * 1024 * 1024
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
        val defaultHttp by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
        }
    }
}
