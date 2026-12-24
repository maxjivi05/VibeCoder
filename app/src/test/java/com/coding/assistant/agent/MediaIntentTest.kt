package com.coding.assistant.agent

import com.coding.assistant.ai.SystemPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaIntentTest {
    @Test
    fun `requests for a file are recognised`() {
        mapOf(
            "Create an image of a red fox" to MediaKind.IMAGE,
            "make me a short video of waves" to MediaKind.VIDEO,
            "Build a landing page and add a hero picture" to MediaKind.IMAGE,
            "generate background music for the menu" to MediaKind.MUSIC,
            "I need a sound effect for the jump" to MediaKind.EFFECT,
            "create audio for the intro" to MediaKind.EFFECT,
            "Record a voiceover that says welcome" to MediaKind.SPEECH,
        ).forEach { (request, kind) -> assertEquals(request, kind, MediaIntent.of(request)) }
    }

    @Test
    fun `code about media is not a request for a file`() {
        listOf(
            "Create an image gallery component", "Make a video player app", "Write a music library API", "Fix the bug in the login form",
            "Add a sound button", "What is in this picture?", "Create an audio converter",
        ).forEach { assertNull(it, MediaIntent.of(it)) }
    }

    @Test
    fun `the model is told it can create media only when it can`() {
        fun prompt(creates: Boolean) = SystemPrompt.build(null, "", "", false, 8_192, creates)
        assertTrue("create_media" in prompt(true))
        assertFalse("create_media" in prompt(false))
    }
}
