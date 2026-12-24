package com.coding.assistant.connectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class ToolInputs(private val schema: JsonObject) {
    val required: Set<String> = requiredOf(schema)
    val names: List<String> = propertiesOf(schema).keys.sortedByDescending { it in required }

    fun fit(arguments: JsonObject): JsonObject = fit(arguments, schema)

    fun describe(): String = buildString { describe(schema, "", 0) }.trimEnd()

    private fun fit(given: JsonObject, owner: JsonObject): JsonObject {
        val known = propertiesOf(owner)
        val needed = requiredOf(owner)
        val out = LinkedHashMap<String, JsonElement>()
        for ((raw, value) in given) {
            val key = if (raw in known) raw else known.keys.singleOrNull { plain(it) == plain(raw) && it !in given } ?: raw
            val spec = known[key]?.let(::resolve)
            if (value is JsonNull && key !in needed && (spec == null || "null" !in typesOf(spec))) continue
            out[key] = if (spec == null) value else fit(value, spec)
        }
        return JsonObject(out)
    }

    private fun fit(value: JsonElement, spec: JsonObject): JsonElement {
        val types = typesOf(spec)
        if (types.isEmpty() || value is JsonNull) return value
        return when (value) {
            is JsonObject -> when {
                "object" in types -> fit(value, spec)
                types == setOf("array") -> JsonArray(listOf(fit(value, itemsOf(spec))))
                else -> value
            }
            is JsonArray -> if ("array" in types) JsonArray(value.map { fit(it, itemsOf(spec)) }) else value
            is JsonPrimitive -> fitPlain(value, spec, types)
        }
    }

    private fun fitPlain(value: JsonPrimitive, spec: JsonObject, types: Set<String>): JsonElement {
        val text = value.content.trim()
        val number = text.toBigDecimalOrNull()
        val whole = number?.takeIf { it.stripTrailingZeros().scale() <= 0 && it.abs() < limit }
        val parsed = if (text.startsWith("{") || text.startsWith("[")) runCatching { Json.parseToJsonElement(text) }.getOrNull() else null
        return when {
            value.isString && "string" in types -> value
            whole != null && ("integer" in types || "number" in types) -> JsonPrimitive(whole.toLong())
            number != null && "number" in types -> JsonPrimitive(number)
            "boolean" in types && text.lowercase() in booleans -> JsonPrimitive(text.lowercase() == "true")
            "object" in types && parsed is JsonObject || "array" in types && parsed is JsonArray -> fit(parsed!!, spec)
            types == setOf("array") -> JsonArray(if (text.isEmpty()) emptyList() else listOf(fit(value, itemsOf(spec))))
            "string" in types -> JsonPrimitive(whole?.toBigInteger()?.toString() ?: value.content)
            else -> value
        }
    }

    private fun StringBuilder.describe(owner: JsonObject, indent: String, depth: Int) {
        val needed = requiredOf(owner)
        for ((key, value) in propertiesOf(owner).entries.sortedByDescending { it.key in needed }) {
            val spec = resolve(value)
            val item = itemsOf(spec)
            val type = typesOf(spec).minus("null").joinToString("|").ifEmpty { "any" } +
                if ("array" in typesOf(spec)) typesOf(item).joinToString("|").ifEmpty { "any" }.let { " of $it" } else ""
            val about = spec.text("description").orEmpty().lineSequence().joinToString(" ") { it.trim() }.take(MAX_ABOUT)
            val options = ((spec["enum"] ?: item["enum"]) as? JsonArray)?.take(MAX_OPTIONS)
                ?.joinToString("|", " one of ") { (it as? JsonPrimitive)?.content.orEmpty() }.orEmpty()
            appendLine("$indent- $key ($type${if (key in needed) ", required" else ""})$options $about".trimEnd())
            if (depth < MAX_DEPTH) describe(if (propertiesOf(spec).isEmpty()) item else spec, "$indent  ", depth + 1)
        }
    }

    private fun resolve(node: JsonElement?, depth: Int = 0): JsonObject {
        val spec = node as? JsonObject ?: return JsonObject(emptyMap())
        if (depth > MAX_LINKS) return spec
        spec.text("\$ref")?.takeIf { it.startsWith("#/") }?.let { link ->
            val target = link.removePrefix("#/").split('/').fold(schema as JsonElement?) { at, step -> (at as? JsonObject)?.get(step) }
            return JsonObject(resolve(target, depth + 1) + (spec - "\$ref"))
        }
        val offered = choices.firstNotNullOfOrNull { spec[it] as? JsonArray } ?: return spec
        val real = offered.map { resolve(it, depth + 1) }.filterNot { it.text("type") == "null" }
        if (real.isEmpty()) return spec
        val types = (real.flatMap(::typesOf) + if (real.size < offered.size) listOf("null") else emptyList()).distinct()
        return JsonObject((real.singleOrNull() ?: emptyMap()) + (spec - choices) + ("type" to JsonArray(types.map(::JsonPrimitive))))
    }

    private fun itemsOf(spec: JsonObject) = resolve(spec["items"])

    private companion object {
        const val MAX_ABOUT = 160
        const val MAX_OPTIONS = 20
        const val MAX_DEPTH = 2
        const val MAX_LINKS = 6
        val limit = Long.MAX_VALUE.toBigDecimal()
        val choices = setOf("anyOf", "oneOf", "allOf")
        val booleans = setOf("true", "false")

        fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        fun plain(name: String) = name.lowercase().filter(Char::isLetterOrDigit)

        fun propertiesOf(spec: JsonObject): JsonObject = spec["properties"] as? JsonObject ?: JsonObject(emptyMap())

        fun requiredOf(spec: JsonObject): Set<String> =
            (spec["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()

        fun typesOf(spec: JsonObject): Set<String> = when (val type = spec["type"]) {
            is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
            is JsonPrimitive -> setOf(type.content)
            else -> if ("properties" in spec) setOf("object") else emptySet()
        }
    }
}
