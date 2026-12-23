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

    @Test
    fun `parameter style calls parse in both layouts`() {
        val inline = callsOf("<tool_call><function=execute_web_research><parameter=query>DroidDeck latest release</parameter></function></tool_call>")
        assertEquals("execute_web_research", inline.single().name)
        assertEquals("DroidDeck latest release", arg(inline.single().arguments, "query"))

        val framed = callsOf(
            "I will write it.\n<tool_call>\n<function=write_file>\n<parameter=filePath>\na.json\n</parameter>\n" +
                "<parameter=content>\n{\"function\": \"x\", \"args\": {}}\n\n</parameter>\n</function>\n</tool_call>",
        )
        assertEquals("write_file", framed.single().name)
        assertEquals("a.json", arg(framed.single().arguments, "filePath"))
        assertEquals("{\"function\": \"x\", \"args\": {}}\n", arg(framed.single().arguments, "content"))
    }

    @Test
    fun `parameter style calls keep numbers as written and allow none or several`() {
        val calls = callsOf(
            "<tool_call><function=write_file><parameter=filePath>v</parameter><parameter=content>5</parameter></function></tool_call>\n" +
                "<tool_call><function=git></function></tool_call>",
        )
        assertEquals(listOf("write_file", "git"), calls.map { it.name })
        assertEquals("5", arg(calls[0].arguments, "content"))
        assertEquals("{}", calls[1].arguments)
    }

    @Test
    fun `a cut off parameter style call is malformed and hidden while streaming`() {
        val cut = "Saving.\n<tool_call><function=write_file><parameter=filePath>a.txt</parameter><parameter=content>half"
        assertEquals("Saving.", (parser.parse(cut) as FunctionCallingInterpreter.ParseResult.Malformed).prose)
        assertEquals("Saving.", parser.visiblePart(cut))
        assertEquals("Saving.", parser.visiblePart("Saving.\n<function="))
    }

    @Test
    fun `the tool being written is known before the call is complete`() {
        assertEquals("write_file", parser.pendingTool("Saving.\n<tool_call><function=write_file><parameter=content>half"))
        assertEquals("read_file", parser.pendingTool("{\"function\": \"read_file\", \"args\""))
        assertEquals(null, parser.pendingTool("<tool_call><function=write_f"))
        assertEquals(null, parser.pendingTool("A function is a block of code."))
    }

    @Test
    fun `a file that is cut off keeps its complete lines`() {
        val body = (1..8).joinToString("\\n") { "line $it \\\"q\\\"" }
        val cut = """{"filePath":"a.html","content":"$body\nhalf a li\"""
        fun argsOf(result: FunctionCallingInterpreter.ParseResult) =
            ToolRegistry.parseArgs((result as FunctionCallingInterpreter.ParseResult.FunctionCallDetected).calls.single().arguments)!!
        val native = argsOf(FunctionCallingInterpreter().read(com.coding.assistant.ai.ModelReply(calls = listOf(com.coding.assistant.ai.ModelReply.Call("write_file", cut)))))
        assertEquals((1..8).joinToString("") { "line $it \"q\"\n" }, native["content"])
        assertEquals(true, native.flag("cutOff"))
        val text = argsOf(FunctionCallingInterpreter().parse("Here:\n{\"function\": \"write_file\", \"args\": $cut"))
        assertEquals("a.html", text["filePath"])
        assertEquals(native["content"], text["content"])
        assertEquals("a finished text with a later mistake is not a cut-off file", null, CutOffWrite.repair("""{"filePath":"a","content":"$body\n" oops"""))
        assertEquals("too little to keep", null, CutOffWrite.repair("""{"filePath":"a","content":"one\ntwo"""))
    }
}
