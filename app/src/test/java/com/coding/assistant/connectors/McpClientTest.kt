package com.coding.assistant.connectors

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpClientTest {
    private val seen = ArrayList<Request>()

    private fun client(reply: (method: String, id: String) -> Triple<Int, String, String>) = McpClient(
        "https://mcp.example/mcp",
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().also { seen += it }
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val method = Regex(""""method":"([^"]+)"""").find(body)!!.groupValues[1]
            val id = Regex(""""id":(\d+)""").find(body)?.groupValues?.get(1).orEmpty()
            val (code, type, text) = reply(method, id)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .header("Content-Type", type).header("Mcp-Session-Id", "s1")
                .body(text.toResponseBody(type.toMediaType())).build()
        }.build(),
    ) { refused -> if (refused == null) token else renewed }

    private var token: String? = "tok"
    private var renewed: String? = null

    private fun result(id: String, body: String) = """{"jsonrpc":"2.0","id":$id,"result":$body}"""

    @Test
    fun `initializes once then lists and calls tools over json and event streams`() = runBlocking {
        val mcp = client { method, id ->
            when (method) {
                "initialize" -> Triple(200, "application/json", result(id, """{"protocolVersion":"2025-06-18"}"""))
                "tools/list" -> Triple(200, "text/event-stream", "event: message\ndata: ${result(id, """{"tools":[{"name":"find","inputSchema":{}}]}""")}\n\n")
                "tools/call" -> Triple(200, "application/json", result(id, """{"content":[{"type":"text","text":"hi"}]}"""))
                else -> Triple(202, "application/json", "")
            }
        }
        assertEquals(listOf("find"), mcp.listTools().map { it.name })
        assertEquals("hi", mcp.callTool("find", JsonObject(emptyMap())).getOrThrow())
        assertEquals(4, seen.size)
        assertEquals("s1", seen.last().header("Mcp-Session-Id"))
        assertEquals("Bearer tok", seen.last().header("Authorization"))
    }

    @Test
    fun `a refused token is explained`() = runBlocking {
        val error = runCatching { client { _, _ -> Triple(401, "text/plain", "") }.listTools() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("check the token"))
    }

    @Test
    fun `an expired token is renewed once and the call repeated`() = runBlocking {
        renewed = "new"
        val mcp = client { method, id ->
            when {
                seen.last().header("Authorization") == "Bearer tok" -> Triple(401, "text/plain", "")
                method == "tools/list" -> Triple(200, "application/json", result(id, """{"tools":[]}""")).also { token = "new" }
                else -> Triple(200, "application/json", result(id, "{}"))
            }
        }
        assertTrue(mcp.listTools().isEmpty())
        assertEquals("Bearer new", seen.last().header("Authorization"))
    }

    @Test
    fun `resources and prompts become tools when the server has them`() = runBlocking {
        val mcp = client { method, id ->
            Triple(
                200, "application/json",
                result(
                    id,
                    when (method) {
                        "initialize" -> """{"capabilities":{"tools":{},"resources":{}}}"""
                        "tools/list" -> """{"tools":[{"name":"send","annotations":{"readOnlyHint":false}}]}"""
                        "resources/list" -> """{"resources":[{"uri":"doc://1","name":"Manual"}]}"""
                        "resources/read" -> """{"contents":[{"uri":"doc://1","text":"page one"}]}"""
                        else -> "{}"
                    },
                ),
            )
        }
        val tools = mcp.listTools()
        assertEquals(listOf("send", "list_resources", "read_resource"), tools.map { it.name })
        assertEquals(listOf(false, true, true), tools.map { it.readOnly })
        assertEquals("- doc://1: Manual", mcp.callTool("list_resources", JsonObject(emptyMap())).getOrThrow())
        assertEquals("page one", mcp.callTool("read_resource", JsonObject(emptyMap())).getOrThrow())
    }

    @Test
    fun `servers without a handshake are used the new way`() = runBlocking {
        val mcp = client { method, id ->
            when (method) {
                "initialize" -> Triple(200, "application/json", """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"no"}}""")
                "server/discover" -> Triple(200, "application/json", result(id, """{"capabilities":{"tools":{}}}"""))
                else -> Triple(200, "application/json", result(id, """{"tools":[{"name":"find"}]}"""))
            }
        }
        assertEquals(listOf("find"), mcp.listTools().map { it.name })
        assertEquals("tools/list", seen.last().header("Mcp-Method"))
        assertEquals("2026-07-28", seen.last().header("MCP-Protocol-Version"))
        assertTrue("clientCapabilities" in Buffer().also { seen.last().body!!.writeTo(it) }.readUtf8())
    }
}
