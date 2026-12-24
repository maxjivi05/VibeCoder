package com.coding.assistant.ui

import com.coding.assistant.ui.StagedAttachment.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentKindTest {
    private val binary = byteArrayOf(0x47, 0x40, 0, 0x10, 0)

    @Test
    fun `text is a file whatever its name or type says`() {
        val code = "export const a = 1\n".toByteArray()
        assertEquals(Kind.FILE, AttachmentImporter.kindOf("app.ts", "video/mp2ts", code))
        assertEquals(Kind.FILE, AttachmentImporter.kindOf("app.ts", "", code))
        assertEquals(Kind.FILE, AttachmentImporter.kindOf("logo.svg", "image/svg+xml", "<svg/>".toByteArray()))
        assertEquals(Kind.FILE, AttachmentImporter.kindOf("logo.svg", "image/svg+xml", binary))
    }

    @Test
    fun `media keeps its kind`() {
        assertEquals(Kind.VIDEO, AttachmentImporter.kindOf("clip.ts", "video/mp2ts", binary))
        assertEquals(Kind.IMAGE, AttachmentImporter.kindOf("a.png", "", binary))
        assertEquals(Kind.AUDIO, AttachmentImporter.kindOf("a", "audio/mpeg", binary))
        assertEquals(Kind.FILE, AttachmentImporter.kindOf("a.zip", "application/zip", binary))
    }

    @Test
    fun `a character cut at the end of the probe is still text`() {
        val text = "né".toByteArray()
        assertTrue(AttachmentImporter.isText(text.copyOf(2)))
        assertFalse(AttachmentImporter.isText(byteArrayOf(-1, -40, -1, -32)))
    }
}
