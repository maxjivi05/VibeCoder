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
    fun `a plain request for a file is handled by the app itself`() {
        mapOf(
            "make a image of DroidDeck running on a phone." to MediaKind.IMAGE,
            "Can you please create a high quality photo of a cat" to MediaKind.IMAGE,
            "generate a 10 second song about rain" to MediaKind.MUSIC,
            "Make me a video of waves at sunset" to MediaKind.VIDEO,
            "create a sound effect of a door closing" to MediaKind.EFFECT,
        ).forEach { (request, kind) -> assertEquals(request, kind, MediaIntent.only(request)) }
        listOf(
            "Build a landing page and add a hero picture", "make an svg image of a star", "Create an image gallery component", "How do I create an image in Python?",
            "create an image of a fox and add it to index.html", "Fix the login form", "The build fails when I create an image",
        ).forEach { assertNull(it, MediaIntent.only(it)) }
        val song = MediaIntent.request(MediaKind.MUSIC, "generate a 10 second song about rain", "")
        assertEquals(10, song.seconds)
        assertEquals("generate a 10 second song about rain", song.prompt)
        assertTrue(MediaIntent.request(MediaKind.IMAGE, "make a wide image of DroidDeck", "x").let { it.width > it.height && "droiddeck" in it.path })
    }

    @Test
    fun `the picture is asked for in the user's own words first`() {
        fun prompt(request: String, described: String) = MediaIntent.request(MediaKind.IMAGE, request, described).prompt
        assertEquals("a photo of a game running on a phone. Two hands hold it.", prompt("make a photo of a game running on a phone.", "Two hands hold it."))
        assertEquals("an image of a red fox", prompt("Can you please create me an image of a red fox!", ""))
        val made = MediaIntent.request(MediaKind.IMAGE, "draw a [big]\nfox", "").copy(path = "assets/a.png")
        assertEquals("![a big fox](assets/a.png)", MediaIntent.shown(made))
    }

    @Test
    fun `the model is told it can create media only when it can`() {
        fun prompt(creates: Boolean) = SystemPrompt.build(null, "", "", false, 8_192, creates)
        assertTrue("create_media" in prompt(true))
        assertFalse("create_media" in prompt(false))
    }
}
