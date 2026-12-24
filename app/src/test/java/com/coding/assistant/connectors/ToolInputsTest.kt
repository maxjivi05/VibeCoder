package com.coding.assistant.connectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolInputsTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val inputs = ToolInputs(
        json(
            """{"type":"object","required":["title","when"],"${'$'}defs":{"Time":{"type":"object","required":["at"],
            "properties":{"at":{"type":"string","description":"ISO time"},"zone":{"type":"string"}}}},"properties":{
            "title":{"type":"string"},"count":{"type":"integer"},"ratio":{"type":"number"},"notify":{"type":"boolean"},
            "guests":{"type":"array","items":{"type":"string"}},"ids":{"type":"array","items":{"type":"integer"}},
            "when":{"${'$'}ref":"#/${'$'}defs/Time"},"limit":{"anyOf":[{"type":"integer"},{"type":"null"}]},
            "kind":{"type":"string","enum":["a","b"]},"free":{}}}""",
        ),
    )

    private fun fit(text: String) = inputs.fit(json(text))

    @Test
    fun `text is turned into the type the tool wants`() = assertEquals(
        json("""{"title":"5","count":10,"ratio":1.5,"notify":true,"limit":3}"""),
        fit("""{"title":5,"count":"10","ratio":"1.5","notify":"True","limit":3.0}"""),
    )

    @Test
    fun `single values and json text become lists and objects`() = assertEquals(
        json("""{"guests":["a@b.c"],"ids":[1,2],"when":{"at":"9:00"}}"""),
        fit("""{"guests":"a@b.c","ids":"[\"1\",2]","when":"{\"at\":\"9:00\"}"}"""),
    )

    @Test
    fun `values that fit are not changed`() {
        val text = """{"title":"12","count":7,"guests":["1"],"free":"x","unknown":"3"}"""
        assertEquals(json(text), fit(text))
    }

    @Test
    fun `empty optional values are left out unless the tool allows them`() =
        assertEquals(json("""{"title":null,"limit":null}"""), fit("""{"title":null,"count":null,"limit":null}"""))

    @Test
    fun `argument names are matched without case and separators`() =
        assertEquals(json("""{"title":"x","count":1}"""), fit("""{"Title":"x","COUNT":1}"""))

    @Test
    fun `nested arguments and choices are described`() {
        val text = inputs.describe()
        assertTrue(text, text.lines().first().startsWith("- title (string, required)"))
        assertTrue(text, "- when (object, required)\n  - at (string, required) ISO time" in text)
        assertTrue(text, "- ids (array of integer)" in text)
        assertTrue(text, "- limit (integer)" in text)
        assertTrue(text, "one of a|b" in text)
    }
}
