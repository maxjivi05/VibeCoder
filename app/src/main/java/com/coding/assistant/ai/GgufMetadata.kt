package com.coding.assistant.ai

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

data class GgufMetadata(
    val architecture: String,
    val name: String,
    val layers: Int,
    val embedding: Int,
    val heads: Int,
    val kvHeads: Int,
    val keyLength: Int,
    val valueLength: Int,
    val trainedContext: Int,
    val attentionInterval: Int = 1,
) {
    val kvBytesPerToken: Long
        get() {
            val perHead = if (heads > 0) embedding / heads else 0
            val key = if (keyLength > 0) keyLength else perHead
            val value = if (valueLength > 0) valueLength else perHead
            val kv = if (kvHeads > 0) kvHeads else heads
            val attentionLayers = (layers / attentionInterval.coerceAtLeast(1)).coerceAtLeast(1)
            return attentionLayers.toLong() * kv * (key + value) * Q8_BYTES_NUM / Q8_BYTES_DEN
        }

    companion object {
        private const val Q8_BYTES_NUM = 34L
        private const val Q8_BYTES_DEN = 32L
        private const val MAX_STRING = 1 shl 20
        private const val MAX_ENTRIES = 4096L

        fun isGguf(file: File): Boolean = try {
            file.inputStream().use { input ->
                val magic = ByteArray(4)
                DataInputStream(input).readFully(magic)
                String(magic, Charsets.US_ASCII) == "GGUF"
            }
        } catch (_: Exception) { false }

        fun read(file: File): GgufMetadata? = try {
            file.inputStream().use { read(it) }
        } catch (_: Exception) { null }

        fun read(input: InputStream): GgufMetadata? {
            val reader = Reader(DataInputStream(BufferedInputStream(input, 1 shl 16)))
            if (reader.magic() != "GGUF") return null
            if (reader.u32() < 2) return null
            reader.u64()
            val count = reader.u64().coerceIn(0, MAX_ENTRIES)
            val values = HashMap<String, Any>()
            try {
                for (i in 0 until count) {
                    val key = reader.string()
                    if (key.startsWith("tokenizer.") && "general.architecture" in values) break
                    reader.value(reader.u32().toInt())?.let { values[key] = it }
                }
            } catch (_: EOFException) {
                if ("general.architecture" !in values) return null
            }
            val arch = values["general.architecture"] as? String ?: return null
            fun int(key: String) = (values["$arch.$key"] as? Number)?.toInt() ?: 0
            return GgufMetadata(
                architecture = arch,
                name = values["general.name"] as? String ?: "",
                layers = int("block_count"),
                embedding = int("embedding_length"),
                heads = int("attention.head_count"),
                kvHeads = int("attention.head_count_kv"),
                keyLength = int("attention.key_length"),
                valueLength = int("attention.value_length"),
                trainedContext = int("context_length"),
                attentionInterval = int("full_attention_interval").coerceAtLeast(1),
            )
        }
    }

    private class Reader(private val input: DataInputStream) {
        fun magic(): String = String(ByteArray(4).also { input.readFully(it) }, Charsets.US_ASCII)
        fun u32(): Long = Integer.reverseBytes(input.readInt()).toLong() and 0xFFFFFFFFL
        fun u64(): Long = java.lang.Long.reverseBytes(input.readLong())

        fun string(): String {
            val size = u64()
            if (size !in 0..MAX_STRING.toLong()) throw EOFException("bad string length $size")
            return String(ByteArray(size.toInt()).also { input.readFully(it) }, Charsets.UTF_8)
        }

        fun value(type: Int): Any? = when (type) {
            0, 1, 7 -> input.readUnsignedByte()
            2, 3 -> { skip(2); null }
            4, 5 -> u32()
            6 -> { skip(4); null }
            8 -> string()
            9 -> array()
            10, 11 -> u64()
            12 -> { skip(8); null }
            else -> throw EOFException("unknown value type $type")
        }

        private fun array(): Any? {
            val type = u32().toInt()
            val size = u64()
            var max: Long? = null
            for (i in 0 until size) {
                val item = value(type)
                if (item is Number) max = maxOf(max ?: Long.MIN_VALUE, item.toLong())
            }
            return max
        }

        private fun skip(bytes: Int) {
            input.readFully(ByteArray(bytes))
        }
    }
}
