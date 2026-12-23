package com.coding.assistant.connectors

import android.content.Context
import com.coding.assistant.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class Connector(
    val id: String,
    val name: String,
    val url: String,
    val summary: String = "",
    val auth: Auth = Auth.NONE,
    val scope: String? = null,
    val custom: Boolean = false,
    val enabled: Boolean = false,
    val toolNames: List<String> = emptyList(),
)

enum class Auth { NONE, TOKEN, SIGN_IN, GOOGLE }

enum class ConnectorError { INVALID_URL, DUPLICATE }

class ConnectorManager(context: Context, private val githubToken: () -> String?) {
    private val prefs = context.getSharedPreferences("connectors", Context.MODE_PRIVATE)
    private val secrets = SecretStore(context, "connector_tokens")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Connector.serializer())
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val tools = ConcurrentHashMap<String, List<McpTool>>()

    private val http = McpClient.defaultHttp
    private val oauth = OAuth(http)
    private val refreshing = Mutex()
    private val _signingIn = MutableStateFlow(false)
    val signingIn: StateFlow<Boolean> = _signingIn

    private val _connectors = MutableStateFlow(load())
    val connectors: StateFlow<List<Connector>> = _connectors

    private fun load(): List<Connector> {
        val saved = runCatching {
            json.decodeFromString(serializer, prefs.getString(KEY, null) ?: "[]")
        }.getOrDefault(emptyList()).associateBy { it.id }
        val presets = ConnectorCatalog.presets.map { preset ->
            saved[preset.id]?.let { preset.copy(enabled = it.enabled, toolNames = it.toolNames) } ?: preset
        }
        return presets + saved.values.filter { it.custom }
    }

    private fun change(transform: (List<Connector>) -> List<Connector>) {
        _connectors.update(transform)
        prefs.edit().putString(KEY, json.encodeToString(serializer, _connectors.value)).apply()
    }

    fun active(): List<Connector> = _connectors.value.filter { it.enabled }

    fun hasToken(id: String): Boolean = tokenFor(id) != null

    fun isPrivate(id: String): Boolean =
        _connectors.value.any { (it.id.equals(id, true) || it.name.equals(id, true) || id.isEmpty()) && it.enabled && (it.custom || hasToken(it.id) || signedIn(it.id)) }

    fun signedIn(id: String): Boolean = secrets["$id$GRANT"] != null

    val googleClientId: String? get() = secrets[GOOGLE_ID]

    fun setGoogleClient(id: String, secret: String) {
        secrets[GOOGLE_ID] = id
        secrets[GOOGLE_SECRET] = secret
    }

    suspend fun signIn(id: String, page: String, open: suspend (url: String) -> Unit): Result<List<McpTool>> {
        val connector = _connectors.value.first { it.id == id }
        _signingIn.value = true
        val granted = attempt {
            val client = if (connector.auth == Auth.GOOGLE) OAuthClient(googleClientId ?: throw SignInNeeded(), secrets[GOOGLE_SECRET]) else null
            save(id, oauth.signIn(oauth.discover(connector.url), client, connector.scope, page, open))
        }.also { _signingIn.value = false }
        return granted.fold({ enable(id) }, { Result.failure(it) })
    }

    fun signOut(id: String) {
        secrets["$id$GRANT"] = null
        disable(id)
    }

    private fun save(id: String, grant: OAuthGrant) {
        secrets["$id$GRANT"] = json.encodeToString(OAuthGrant.serializer(), grant)
    }

    private suspend fun access(id: String, refused: String?): String? = refreshing.withLock {
        tokenFor(id)?.let { return@withLock it.takeIf { token -> token != refused } }
        val grant = secrets["$id$GRANT"]?.let { runCatching { json.decodeFromString(OAuthGrant.serializer(), it) }.getOrNull() } ?: return@withLock null
        if (!grant.expired() && grant.access != refused) return@withLock grant.access
        try {
            oauth.refresh(grant).also { save(id, it) }.access
        } catch (e: SignInNeeded) {
            secrets["$id$GRANT"] = null
            throw e
        }
    }

    private fun tokenFor(id: String): String? =
        secrets[id] ?: if (id == ConnectorCatalog.GITHUB) githubToken() else null

    fun setToken(id: String, token: String) {
        secrets[id] = token
        forget(id)
    }

    fun addCustom(name: String, url: String, token: String): ConnectorError? {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) return ConnectorError.INVALID_URL
        val id = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { uri.host }
        if (_connectors.value.any { it.id == id }) return ConnectorError.DUPLICATE
        secrets[id] = token
        change { it + Connector(id = id, name = name.trim().ifEmpty { uri.host }, url = url.trim(), custom = true) }
        return null
    }

    fun remove(id: String) {
        secrets[id] = null
        secrets["$id$GRANT"] = null
        forget(id)
        change { list -> list.filterNot { it.id == id && it.custom } }
    }

    fun disable(id: String) {
        forget(id)
        change { list -> list.map { if (it.id == id) it.copy(enabled = false) else it } }
    }

    suspend fun enable(id: String): Result<List<McpTool>> {
        forget(id)
        val connector = _connectors.value.first { it.id == id }
        if (connector.auth != Auth.NONE && !hasToken(id) && !signedIn(id)) return Result.failure(SignInNeeded())
        val result = toolsOf(id)
        result.onSuccess { found ->
            change { list ->
                list.map { if (it.id == id) it.copy(enabled = true, toolNames = found.map(McpTool::name)) else it }
            }
        }
        return result
    }

    fun forget(id: String) {
        clients.remove(id)
        tools.remove(id)
    }

    suspend fun toolsOf(id: String): Result<List<McpTool>> {
        tools[id]?.let { return Result.success(it) }
        return attempt { client(id).listTools().also { tools[id] = it } }
    }

    suspend fun call(id: String, tool: String, arguments: kotlinx.serialization.json.JsonObject): Result<String> =
        attempt { client(id).callTool(tool, arguments).getOrThrow() }

    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun client(id: String): McpClient {
        val connector = _connectors.value.firstOrNull { it.id == id } ?: error("Unknown connector: $id")
        return clients.getOrPut(id) { McpClient(connector.url, http) { refused -> access(id, refused) } }
    }

    private companion object {
        const val KEY = "connectors"
        const val GRANT = ".grant"
        const val GOOGLE_ID = "${ConnectorCatalog.GOOGLE}.id"
        const val GOOGLE_SECRET = "${ConnectorCatalog.GOOGLE}.secret"
    }
}
