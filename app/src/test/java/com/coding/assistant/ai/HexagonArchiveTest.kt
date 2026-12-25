package com.coding.assistant.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HexagonArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `every supported npu generation is packed for the chat engine`() = check("hexagon", listOf(73, 75, 79, 81, 85))

    @Test
    fun `every supported npu generation is packed for the picture engine`() = check("hexagon-pictures", listOf(73, 75, 79, 81))

    private fun check(name: String, versions: List<Int>) {
        HexagonArchive.unpack(File("src/main/assets/$name.zip.xz").inputStream(), folder.root)
        assertEquals(versions.map { "libggml-htp-v$it.so" }, folder.root.list().orEmpty().sorted())
        for (version in versions) {
            val bytes = File(folder.root, "libggml-htp-v$version.so").readBytes()
            assertTrue(bytes.copyOfRange(1, 4).decodeToString() == "ELF")
            assertEquals("%02x".format(bytes[36]), "$version")
        }
    }
}
