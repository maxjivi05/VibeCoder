package com.coding.assistant.connectors

import android.app.PendingIntent
import android.content.Context
import com.coding.assistant.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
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
) {
    val needsAccount: Boolean get() = auth == Auth.TOKEN || auth == Auth.SIGN_IN || auth == Auth.GOOGLE
}

enum class Auth { NONE, OPTIONAL, TOKEN, SIGN_IN, GOOGLE }

sealed interface Attempt {
    data class Running(val signingIn: Boolean) : Attempt
    data class Failed(val message: String) : Attempt
    data object OwnKey : Attempt
}

enum class ConnectorError { INVALID_URL, DUPLICATE }

class ConnectorManager(context: Context, private val scope: CoroutineScope, private val githubToken: () -> String?) {
    private val prefs = context.getSharedPreferences("connectors", Context.MODE_PRIVATE)
    private val secrets = SecretStore(context, "connector_tokens")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Connector.serializer())
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val tools = ConcurrentHashMap<String, List<McpTool>>()

    private val http = McpClient.defaultHttp
    private val oauth = OAuth(http)
    val google = GoogleAccess(context)
    private val refreshing = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _attempts = MutableStateFlow<Map<String, Attempt>>(emptyMap())
    val attempts: StateFlow<Map<String, Attempt>> = _attempts
    val signingIn: Flow<Boolean> = _attempts.map { all -> all.values.any { it == Attempt.Running(signingIn = true) } }.distinctUntilChanged()
    private val _accountChanges = MutableStateFlow(0)
    val accountChanges: StateFlow<Int> = _accountChanges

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
        _connectors.value.any { (it.id.equals(id, true) || it.name.equals(id, true) || id.isEmpty()) && it.enabled && (it.custom || hasAccount(it.id)) }

    fun signedIn(id: String): Boolean = secrets["$id$GRANT"] != null

    val googleClientId: String? get() = secrets[GOOGLE_ID]

    fun setGoogleClient(id: String, secret: String) {
        secrets[GOOGLE_ID] = id
        secrets[GOOGLE_SECRET] = secret
    }

    fun signInWithGoogle(id: String, ask: suspend (PendingIntent) -> Unit) {
        cancelSignIn()
        work(id, signingIn = true) {
            save(id, google.signIn(find(id).scope.orEmpty(), ask))
            enable(id)
        }
    }

    fun signIn(id: String, page: String, open: suspend (url: String) -> Unit) {
        cancelSignIn()
        work(id, signingIn = true) {
            val connector = find(id)
            val client = if (connector.auth == Auth.GOOGLE) OAuthClient(googleClientId ?: throw SignInNeeded(), secrets[GOOGLE_SECRET]) else null
            save(id, oauth.signIn(oauth.discover(connector.url), client, connector.scope, page, open))
            enable(id)
        }
    }

    fun connect(id: String, page: String, open: suspend (url: String) -> Unit) = work(id, signingIn = false) {
        try {
            enable(id)
        } catch (e: McpClient.Refused) {
            if (hasToken(id)) throw e
            signIn(id, page, open)
        }
    }

    private fun work(id: String, signingIn: Boolean, block: suspend () -> Unit) {
        jobs.remove(id)?.cancel()
        val running = Attempt.Running(signingIn)
        _attempts.update { it + (id to running) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val failure = attempt { block() }.exceptionOrNull()
            if (jobs[id] !== coroutineContext[Job]) return@launch
            val outcome = when (failure) {
                null, is SignInCancelled -> null
                is OwnKeyNeeded -> Attempt.OwnKey
                else -> Attempt.Failed(failure.message ?: failure.javaClass.simpleName)
            }
            _attempts.update { if (outcome == null) it - id else it + (id to outcome) }
        }
        jobs[id] = job
        job.start()
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        _attempts.update { it - id }
    }

    fun cancelSignIn() = _attempts.value.filterValues { it == Attempt.Running(signingIn = true) }.keys.forEach(::cancel)

    private fun find(id: String): Connector = _connectors.value.firstOrNull { it.id == id } ?: throw IOException("Unknown connector: $id")

    fun signOut(id: String) {
        setGrant(id, null)
        disable(id)
    }

    private fun save(id: String, grant: OAuthGrant) = setGrant(id, json.encodeToString(OAuthGrant.serializer(), grant))

    private fun setGrant(id: String, grant: String?) {
        secrets["$id$GRANT"] = grant
        accountChanged()
    }

    private fun accountChanged() = _accountChanges.update { it + 1 }

    private suspend fun access(id: String, refused: String?): String? = refreshing.withLock {
        tokenFor(id)?.let { return@withLock it.takeIf { token -> token != refused } }
        val grant = secrets["$id$GRANT"]?.let { runCatching { json.decodeFromString(OAuthGrant.serializer(), it) }.getOrNull() } ?: return@withLock null
        if (!grant.expired() && grant.access != refused) return@withLock grant.access
        try {
            val fresh = if (grant.client.id == ConnectorCatalog.GOOGLE) google.renew(grant) else oauth.refresh(grant)
            save(id, fresh)
            fresh.access
        } catch (e: SignInNeeded) {
            setGrant(id, null)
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
        cancel(id)
        secrets[id] = null
        setGrant(id, null)
        forget(id)
        change { list -> list.filterNot { it.id == id && it.custom } }
    }

    fun disable(id: String) {
        cancel(id)
        forget(id)
        change { list -> list.map { if (it.id == id) it.copy(enabled = false) else it } }
    }

    private suspend fun enable(id: String) {
        forget(id)
        if (find(id).needsAccount && !hasAccount(id)) throw SignInNeeded()
        val found = toolsOf(id).getOrThrow()
        change { list -> list.map { if (it.id == id) it.copy(enabled = true, toolNames = found.map(McpTool::name)) else it } }
    }

    fun hasAccount(id: String): Boolean = hasToken(id) || signedIn(id)

    fun forget(id: String) {
        clients.remove(id)
        tools.remove(id)
        accountChanged()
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
        val connector = find(id)
        return clients.getOrPut(id) { McpClient(connector.url, http) { refused -> access(id, refused) } }
    }

    private companion object {
        const val KEY = "connectors"
        const val GRANT = ".grant"
        const val GOOGLE_ID = "${ConnectorCatalog.GOOGLE}.id"
        const val GOOGLE_SECRET = "${ConnectorCatalog.GOOGLE}.secret"
    }
}
