package com.coding.assistant.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class FunctionCallingInterpreterTest {
    private val parser = FunctionCallingInterpreter()

    private fun callsOf(text: String) =
        (parser.parse(text) as FunctionCallingInterpreter.ParseResult.FunctionCallDetected).calls

    private fun arg(json: String, key: String): String =
        Json.parseToJsonElement(json).jsonObject[key]!!.jsonPrimitive.content

    @Test
    fun `plain json call parses with nested args intact`() {
        val calls = callsOf(
            """Writing it now.
            {"function": "write_file", "args": {"filePath": "a.html", "content": "<!DOCTYPE html>"}}"""
        )
        assertEquals(1, calls.size)
        assertEquals("write_file", calls[0].name)
        assertEquals("a.html", arg(calls[0].arguments, "filePath"))
        assertEquals("<!DOCTYPE html>", arg(calls[0].arguments, "content"))
    }

    @Test
    fun `gemma tool call with html content executes once and keeps its markup`() {
        val calls = callsOf(
            """<|tool_call|>write_file({"filePath": "i.html", "content": "<div class=\"a\">hi</div>"})"""
        )
        assertEquals("must not be matched by two phases", 1, calls.size)
        assertEquals("<div class=\"a\">hi</div>", arg(calls[0].arguments, "content"))
    }

    @Test
    fun `shell call is never executed twice`() {
        val calls = callsOf("""<|tool_call|>run_shell_command({"command": "rm -rf build"})""")
        assertEquals(1, calls.size)
        assertEquals("rm -rf build", arg(calls[0].arguments, "command"))
    }

    @Test
    fun `content containing braces and quotes parses correctly`() {
        val calls = callsOf(
            """{"function":"write_file","args":{"filePath":"s.css","content":"body { font: \"X\"; }"}}"""
        )
        assertEquals(1, calls.size)
        assertEquals("body { font: \"X\"; }", arg(calls[0].arguments, "content"))
    }

    @Test
    fun `broken json with unescaped quotes is salvaged`() {
        val calls = callsOf(
            """{"function":"write_file","args":{"filePath":"b.html","content":"<p class="x">hi</p>"}}"""
        )
        assertEquals(1, calls.size)
        assertEquals("write_file", calls[0].name)
        assertTrue(arg(calls[0].arguments, "content").contains("<p class="))
    }

    @Test
    fun `junk token syntax is salvaged`() {
        val calls = callsOf(
            """<|tool_call>call:run_shell_command{command:<|"|>./build.sh -p<|"|>}<tool_call|>"""
        )
        assertEquals(1, calls.size)
        assertEquals("run_shell_command", calls[0].name)
        assertEquals("./build.sh -p", arg(calls[0].arguments, "command"))
    }

    @Test
    fun `markdown fenced call with nested args parses`() {
        val calls = callsOf(
            "Here:\n```json\n{\"function\": \"read_file\", \"args\": {\"filePath\": \"x.kt\"}}\n```"
        )
        assertEquals(1, calls.size)
        assertEquals("x.kt", arg(calls[0].arguments, "filePath"))
    }

    @Test
    fun `prose without a call is text only`() {
        val r = parser.parse("The function you want is called write_file, which takes a filePath.")
        assertTrue(r is FunctionCallingInterpreter.ParseResult.TextOnly)
    }

    @Test
    fun `strip call syntax leaves only the prose`() {
        val result = parser.parse(
            """I'll create the file now.
            {"function": "write_file", "args": {"filePath": "a.html", "content": "<h1>x</h1>"}}"""
        ) as FunctionCallingInterpreter.ParseResult.FunctionCallDetected
        assertEquals("I'll create the file now.", result.prose)
    }

    @Test
    fun `a call cut off by the token limit is never run`() {
        val result = parser.parse("""Writing. {"function": "write_file", "args": {"filePath": "a.kt", "content": "fun a""")
        assertEquals(FunctionCallingInterpreter.ParseResult.Malformed("Writing."), result)
    }
}
