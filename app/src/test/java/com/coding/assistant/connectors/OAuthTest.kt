package com.coding.assistant.connectors

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class OAuthTest {
    private val sent = ArrayList<Pair<String, String>>()
    private var issuerFlag = false

    private fun bodyOf(request: Request) = request.body?.let { body -> Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val url = request.url.toString()
        sent += url to bodyOf(request)
        var challenge = ""
        val reply = when (url) {
            "https://mcp.example/a/mcp" -> null.also {
                challenge = """Bearer realm="x", resource_metadata="https://mcp.example/meta", scope="read write""""
            }
            "https://mcp.example/meta" -> """{"resource":"https://mcp.example/a/mcp","authorization_servers":["https://login.example/t"]}"""
            "https://login.example/.well-known/oauth-authorization-server/t" ->
                """{"issuer":"https://login.example/t","authorization_endpoint":"https://login.example/go","token_endpoint":"https://login.example/token",
                   "registration_endpoint":"https://login.example/register","token_endpoint_auth_methods_supported":["none"],
                   "authorization_response_iss_parameter_supported":$issuerFlag}"""
            "https://login.example/register" -> """{"client_id":"app1"}"""
            "https://login.example/token" -> if ("refresh_token=dead" in bodyOf(request)) """{"error":"invalid_grant"}"""
            else """{"access_token":"A","refresh_token":"R","expires_in":3600}"""
            else -> null
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (reply == null) 401 else 200).message("m")
            .header("WWW-Authenticate", challenge).body(reply.orEmpty().toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun visit(address: String): Int = (URL(address).openConnection() as HttpURLConnection).run { responseCode.also { disconnect() } }

    private suspend fun signIn(answer: (state: String) -> String): Pair<okhttp3.HttpUrl, Result<OAuthGrant>> = kotlinx.coroutines.coroutineScope {
        val oauth = OAuth(http)
        val server = oauth.discover("https://mcp.example/a/mcp")
        var opened: okhttp3.HttpUrl? = null
        val result = runCatching {
            oauth.signIn(server, null, null, "<p>ok</p>") { url ->
                opened = url.toHttpUrl()
                val back = opened!!.queryParameter("redirect_uri")!!
                async(kotlinx.coroutines.Dispatchers.IO) {
                    visit("$back?code=evil&state=wrong")
                    visit("$back?${answer(opened!!.queryParameter("state")!!)}")
                }
            }
        }
        opened!! to result
    }

    @Test
    fun `finds the login server, registers, and trades the code for a token`() = runBlocking {
        val (page, result) = signIn { "code=C1&state=$it" }
        assertEquals("OK", "login.example", page.host)
        assertEquals("app1", page.queryParameter("client_id"))
        assertEquals("read write", page.queryParameter("scope"))
        assertEquals("S256", page.queryParameter("code_challenge_method"))
        assertEquals("https://mcp.example/a/mcp", page.queryParameter("resource"))
        assertTrue(page.queryParameter("redirect_uri")!!.startsWith("http://127.0.0.1:"))
        val grant = result.getOrThrow()
        assertEquals("A" to "R", grant.access to grant.refresh)
        assertFalse(grant.expired())
        val trade = sent.last().second
        assertTrue("code=C1" in trade && "code_verifier=" in trade && "client_secret" !in trade)
    }

    @Test
    fun `an answer from another login server is rejected`() = runBlocking {
        assertTrue(signIn { "code=C1&state=$it&iss=https%3A%2F%2Fevil.example" }.second.isFailure)
        issuerFlag = true
        assertTrue(signIn { "code=C1&state=$it" }.second.isFailure)
        assertTrue(signIn { "code=C1&state=$it&iss=https%3A%2F%2Flogin.example%2Ft" }.second.isSuccess)
    }

    @Test
    fun `refreshing keeps the old key and a dead key asks to sign in`() = runBlocking {
        val grant = OAuthGrant("old", "k", 1, "https://login.example/token", "https://mcp.example/a/mcp", OAuthClient("app1", "s"))
        assertTrue(grant.expired())
        assertEquals("A", OAuth(http).refresh(grant).access)
        assertTrue("client_secret=s" in sent.last().second)
        assertTrue(runCatching { OAuth(http).refresh(grant.copy(refresh = "dead")) }.exceptionOrNull() is SignInNeeded)
    }

    @Test
    fun `challenge fields are read with and without quotes`() {
        assertEquals("a b", OAuth.parameter("""Bearer scope="a b", x=1""", "scope"))
        assertEquals("https://x/y", OAuth.parameter("Bearer resource_metadata=https://x/y", "resource_metadata"))
        assertNull(OAuth.parameter("Bearer realm=x", "scope"))
    }

    @Test
    fun `every sign-in service in the catalog answers`() = runBlocking {
        assumeTrue(System.getProperty("liveNet") == "true")
        val oauth = OAuth(OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).followRedirects(false).build())
        ConnectorCatalog.presets.filter { it.auth == Auth.SIGN_IN || it.auth == Auth.GOOGLE }.forEach { connector ->
            val server = oauth.discover(connector.url)
            println("LIVE ${connector.id} ${server.authorizeUrl} register=${server.registerUrl != null} ${server.methods}")
            assertTrue(connector.id, connector.auth == Auth.GOOGLE || server.registerUrl != null)
        }
        ConnectorCatalog.presets.filter { it.auth == Auth.NONE || it.auth == Auth.GOOGLE }.forEach { connector ->
            println("LIVE ${connector.id} " + runCatching { McpClient(connector.url).listTools().map { it.name } })
        }
    }
}
