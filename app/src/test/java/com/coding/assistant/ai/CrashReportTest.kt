package com.coding.assistant.ai

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class CrashReportTest {
    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest >= 0x80) {
            out.write(((rest and 0x7f) or 0x80).toInt())
            rest = rest ushr 7
        }
        out.write(rest.toInt())
        return out.toByteArray()
    }

    private fun number(field: Int, value: Long) = varint((field shl 3).toLong()) + varint(value)
    private fun block(field: Int, value: ByteArray) = varint((field shl 3 or 2).toLong()) + varint(value.size.toLong()) + value
    private fun text(field: Int, value: String) = block(field, value.toByteArray())

    private fun thread(id: Long, function: String) = block(
        16,
        number(1, id) + block(2, block(4, number(1, 0x1a2b0) + text(4, function) + text(6, "/data/app/x/lib/arm64/libggml-hexagon.so"))),
    )

    @Test
    fun `the crashing thread and its message are described`() {
        val bytes = number(6, 4321) + block(10, number(1, 6) + text(2, "SIGABRT")) +
            text(14, "ggml-hex: fastrpc_mmap failed") + thread(4000, "other") + thread(4321, "flush_batch")
        assertEquals(
            "SIGABRT\nggml-hex: fastrpc_mmap failed\n#0 1a2b0 libggml-hexagon.so flush_batch",
            CrashReport.describe(bytes),
        )
    }

    @Test
    fun `a damaged record does not fail`() {
        val bytes = number(6, 4321) + text(14, "stopped") + byteArrayOf(0x52, 0x7f, 0x01)
        assertEquals("stopped", CrashReport.describe(bytes))
        assertEquals("", CrashReport.describe(ByteArray(0)))
    }
}
