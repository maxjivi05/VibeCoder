package com.coding.assistant.connectors

import com.coding.assistant.net.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Serializable
data class OAuthClient(val id: String, val secret: String? = null, val method: String = POST) {
    companion object {
        const val NONE = "none"
        const val POST = "client_secret_post"
        const val BASIC = "client_secret_basic"
    }
}

@Serializable
data class OAuthGrant(
    val access: String,
    val refresh: String?,
    val expiresAt: Long,
    val tokenUrl: String,
    val resource: String,
    val client: OAuthClient,
) {
    fun expired(now: Long = System.currentTimeMillis()): Boolean = expiresAt in 1..now + EARLY_MS
}

private const val EARLY_MS = 60_000L

data class OAuthServer(
    val issuer: String,
    val authorizeUrl: String,
    val tokenUrl: String,
    val registerUrl: String?,
    val methods: List<String>,
    val scope: String?,
    val resource: String,
    val sendsIssuer: Boolean,
)

class OAuth(private val http: OkHttpClient) {
    suspend fun discover(url: String): OAuthServer {
        val server = url.toHttpUrl()
        val challenge = challenge(url)
        val listed = parameter(challenge, "resource_metadata")?.toHttpUrlOrNull()?.takeIf { it.isHttps }
        val metadata = (listOfNotNull(listed) + wellKnown(server, "oauth-protected-resource")).firstNotNullOfOrNull { fetch(it) }
        val resource = metadata?.text("resource")?.takeIf { it.toHttpUrlOrNull()?.host == server.host } ?: url
        val issuer = (metadata?.get("authorization_servers") as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: server.newBuilder().encodedPath("/").query(null).build().toString()
        val at = issuer.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw IOException("the server names no valid sign-in address")
        val trailing = at.newBuilder().addPathSegments(".well-known/openid-configuration").build()
        val login = (wellKnown(at, "oauth-authorization-server") + wellKnown(at, "openid-configuration") + trailing)
            .firstNotNullOfOrNull { address -> fetch(address)?.takeIf { it.text("authorization_endpoint") != null } }
            ?: throw IOException("this server does not offer sign-in")
        return OAuthServer(
            issuer = login.text("issuer") ?: issuer,
            authorizeUrl = secure(login.text("authorization_endpoint")),
            tokenUrl = secure(login.text("token_endpoint")),
            registerUrl = login.text("registration_endpoint")?.let(::secure),
            methods = login.words("token_endpoint_auth_methods_supported"),
            scope = parameter(challenge, "scope") ?: metadata?.words("scopes_supported")?.joinToString(" ")?.ifEmpty { null },
            resource = resource,
            sendsIssuer = login.text("authorization_response_iss_parameter_supported") == "true",
        )
    }

    suspend fun signIn(
        server: OAuthServer, known: OAuthClient?, scope: String?, page: String, open: suspend (url: String) -> Unit,
    ): OAuthGrant = withContext(Dispatchers.IO) {
        listen().use { socket ->
            val redirect = "http://127.0.0.1:${socket.localPort}$CALLBACK"
            val client = known ?: register(server, redirect)
            val verifier = random()
            val state = random()
            val challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
            val address = server.authorizeUrl.toHttpUrl().newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", client.id)
                .addQueryParameter("redirect_uri", redirect)
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", state)
                .addQueryParameter("resource", server.resource)
                .apply {
                    (scope ?: server.scope)?.let { addQueryParameter("scope", it) }
                    if (server.authorizeUrl.toHttpUrl().host == GOOGLE) {
                        addQueryParameter("access_type", "offline")
                        addQueryParameter("prompt", "consent")
                    }
                }.build()
            open(address.toString())
            val answer = withTimeoutOrNull(WAIT_MS) { waitForAnswer(socket, state, page) } ?: throw IOException("sign-in was not finished in time")
            val issuer = answer.queryParameter("iss")
            if (issuer != null && issuer != server.issuer || issuer == null && server.sendsIssuer) throw IOException("the sign-in answer came from another server")
            answer.queryParameter("error")?.let { throw IOException(answer.queryParameter("error_description") ?: it) }
            val code = answer.queryParameter("code") ?: throw IOException("the sign-in answer has no code")
            val reply = token(
                server.tokenUrl, client,
                mapOf(
                    "grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect,
                    "code_verifier" to verifier, "resource" to server.resource,
                ),
            )
            grant(reply, server.tokenUrl, server.resource, client, null)
        }
    }

    suspend fun refresh(old: OAuthGrant): OAuthGrant {
        val key = old.refresh ?: throw SignInNeeded()
        val reply = token(old.tokenUrl, old.client, mapOf("grant_type" to "refresh_token", "refresh_token" to key, "resource" to old.resource))
        return grant(reply, old.tokenUrl, old.resource, old.client, key)
    }

    private fun grant(reply: JsonObject, tokenUrl: String, resource: String, client: OAuthClient, refresh: String?) = OAuthGrant(
        access = reply.text("access_token") ?: throw IOException("the server sent no access token"),
        refresh = reply.text("refresh_token") ?: refresh,
        expiresAt = reply.text("expires_in")?.toDoubleOrNull()?.let { System.currentTimeMillis() + (it * 1000).toLong() } ?: 0L,
        tokenUrl = tokenUrl, resource = resource, client = client,
    )

    private suspend fun register(server: OAuthServer, redirect: String): OAuthClient {
        val address = server.registerUrl ?: throw IOException("this server needs an app registration, so it cannot be used by sign-in")
        val method = listOf(OAuthClient.NONE, OAuthClient.POST, OAuthClient.BASIC).firstOrNull { it in server.methods } ?: OAuthClient.NONE
        val body = buildJsonObject {
            put("client_name", "VibeCoder")
            put("application_type", "native")
            putJsonArray("redirect_uris") { add(redirect) }
            putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
            putJsonArray("response_types") { add("code") }
            put("token_endpoint_auth_method", method)
        }
        val request = Request.Builder().url(address).header("Accept", JSON).post(body.toString().toRequestBody(JSON.toMediaType())).build()
        val reply = send(request)
        return OAuthClient(
            reply.text("client_id") ?: throw IOException("the server did not register the app"), reply.text("client_secret"),
            reply.text("token_endpoint_auth_method") ?: method,
        )
    }

    private suspend fun token(url: String, client: OAuthClient, fields: Map<String, String>): JsonObject {
        val basic = client.method == OAuthClient.BASIC && client.secret != null
        val form = FormBody.Builder().apply {
            fields.forEach { (key, value) -> add(key, value) }
            if (!basic) {
                add("client_id", client.id)
                client.secret?.let { add("client_secret", it) }
            }
        }.build()
        val request = Request.Builder().url(url).header("Accept", JSON).post(form)
            .apply { if (basic) header("Authorization", Credentials.basic(client.id, client.secret.orEmpty())) }.build()
        return send(request)
    }

    private suspend fun send(request: Request): JsonObject = http.newCall(request).read { response ->
        val text = response.body?.source()?.let { it.request(MAX_BODY); it.buffer.readUtf8() }.orEmpty()
        val reply = parse(text)
        val error = reply?.text("error")
        when {
            error == "invalid_grant" -> throw SignInNeeded()
            !response.isSuccessful || error != null || reply == null ->
                throw IOException(reply?.text("error_description") ?: error ?: "the sign-in server answered HTTP ${response.code}")
            else -> reply
        }
    }

    private suspend fun challenge(url: String): String {
        val probe = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        val request = Request.Builder().url(url).header("Accept", "$JSON, text/event-stream").post(probe.toRequestBody(JSON.toMediaType())).build()
        return http.newCall(request).read { it.header("WWW-Authenticate").orEmpty() }
    }

    private suspend fun fetch(url: HttpUrl): JsonObject? = try {
        http.newCall(Request.Builder().url(url).header("Accept", JSON).build()).read { response ->
            if (!response.isSuccessful) null
            else response.body?.source()?.let { it.request(MAX_BODY); parse(it.buffer.readUtf8()) }
        }
    } catch (_: IOException) {
        null
    }

    private suspend fun waitForAnswer(socket: ServerSocket, state: String, page: String): HttpUrl {
        socket.soTimeout = POLL_MS
        while (true) {
            currentCoroutineContext().ensureActive()
            val visitor = try {
                socket.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            val answer = runCatching {
                visitor.use {
                    it.soTimeout = READ_MS
                    val target = it.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrNull(1).orEmpty()
                    val address = "http://127.0.0.1$target".toHttpUrlOrNull()
                    val ours = address?.encodedPath == CALLBACK && address.queryParameter("state") == state
                    val body = (if (ours) page else "").toByteArray()
                    val status = if (ours) "200 OK" else "404 Not Found"
                    val head = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
                    address.takeIf { ours }
                }
            }.getOrNull()
            if (answer != null) return answer
        }
    }

    private fun listen(): ServerSocket {
        val local = InetAddress.getByName("127.0.0.1")
        fun bind(port: Int) = ServerSocket().apply { bind(InetSocketAddress(local, port), 4) }
        return runCatching { bind(PORT) }.getOrElse { bind(0) }
    }

    companion object {
        private const val PORT = 43_117
        private const val CALLBACK = "/callback"
        private const val WAIT_MS = 5 * 60_000L
        private const val POLL_MS = 500
        private const val READ_MS = 3_000
        private const val MAX_BODY = 512 * 1024L
        private const val JSON = "application/json"
        private const val GOOGLE = "accounts.google.com"
        private val json = Json { ignoreUnknownKeys = true }

        private fun parse(text: String): JsonObject? = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        private fun JsonObject.words(key: String): List<String> =
            (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

        private fun secure(url: String?): String =
            url?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString() ?: throw IOException("the sign-in address is not secure")

        fun wellKnown(url: HttpUrl, name: String): List<HttpUrl> {
            val path = url.encodedPath.trimEnd('/')
            fun at(path: String) = url.newBuilder().encodedPath(path).query(null).build()
            return listOf(at("/.well-known/$name$path"), at("/.well-known/$name")).distinct()
        }

        fun parameter(challenge: String, name: String): String? =
            Regex("""(?:^|[\s,])$name\s*=\s*(?:"([^"]*)"|([^\s,]+))""", RegexOption.IGNORE_CASE).find(challenge)
                ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.ifEmpty { null }

        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun random(): String = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    }
}

class SignInNeeded : IOException("sign in first, in Settings under Connectors")
