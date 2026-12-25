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
    fun `asking for words to be spoken makes speech and not a sound effect`() {
        listOf(
            "make an audio file that says hello, this is your vibe coder.", "Create an audio clip saying \"Welcome back\"", "generate a voice that greets the user",
            "record a voice message for my mom", "I need a recording that tells people we are closed", "make an mp3 of someone reading a short poem",
            "Say good morning everyone out loud", "Create audio that says welcome to my website", "make a wav file saying the code is 1234",
        ).forEach { assertEquals(it, MediaKind.SPEECH, MediaIntent.only(it)) }
        listOf("Build a voice chat app", "Make a voice recorder", "add voice input to the app", "Create an audio player that reads mp3 files", "make a voice assistant app")
            .forEach { assertNull(it, MediaIntent.only(it)) }
        assertNull(MediaIntent.only("I want to add music to my game"))
        assertEquals(MediaKind.EFFECT, MediaIntent.only("I need a sound effect for my game"))
        assertNull(MediaIntent.only("make an audio file that says hi and add it to index.html"))
        assertEquals(MediaKind.VIDEO, MediaIntent.only("make a clip of ocean waves"))
        assertEquals(MediaKind.EFFECT, MediaIntent.only("make an audio clip of ocean waves"))
        assertEquals(MediaKind.MUSIC, MediaIntent.only("make a music clip for the intro"))
    }

    @Test
    fun `vague sound requests are judged and clear ones are not`() {
        assertTrue(MediaIntent.needsJudging("create audio for the intro"))
        assertFalse(MediaIntent.needsJudging("create a sound effect of a door closing"))
        assertFalse(MediaIntent.needsJudging("make an audio file that says hello"))
        assertEquals(MediaKind.SPEECH, MediaIntent.soundKind("Speech."))
        assertEquals(MediaKind.MUSIC, MediaIntent.soundKind("music"))
        assertEquals(MediaKind.EFFECT, MediaIntent.soundKind(""))
    }

    @Test
    fun `quoted words are spoken unchanged and long scripts are kept whole`() {
        assertEquals("Welcome back", MediaIntent.quotedWords("Create an audio clip saying \"Welcome back\" in a male voice"))
        assertNull(MediaIntent.quotedWords("make an audio file that says hello"))
        val script = "word ".repeat(900)
        assertEquals(script, MediaIntent.request(MediaKind.SPEECH, "record a narration", script).prompt)
        assertEquals("es", MediaIntent.code("The code is es."))
        assertEquals("", MediaIntent.code("Spanish"))
        assertFalse(MediaIntent.needsFacts(MediaKind.SPEECH, "make an audio file that says hello"))
        assertTrue(MediaIntent.needsFacts(MediaKind.SPEECH, "Record a narration about black holes"))
    }

    @Test
    fun `only the description is kept from the chat model's reply`() {
        assertEquals("Gentle waves roll in.", MediaIntent.clean(MediaKind.EFFECT, "Gentle waves roll in.\n```json\n{\"seed\": 42}\n```"))
        assertEquals("Gentle waves roll in on sand.", MediaIntent.clean(MediaKind.EFFECT, "Description:\n\nGentle waves roll in on sand."))
        assertEquals("One.\n\nTwo is longer.", MediaIntent.clean(MediaKind.SPEECH, "\"One.\n\nTwo is longer.\""))
        assertEquals("", MediaIntent.clean(MediaKind.EFFECT, ""))
        assertTrue("a loud horn" in MediaIntent.question(MediaKind.EFFECT, "make a sound of a loud horn"))
        assertEquals(MediaKind.MUSIC, MediaIntent.only("make a 15 second rap about coding with vocals"))
    }

    @Test
    fun `voice and singing follow the request`() {
        fun voice(request: String) = MediaIntent.request(MediaKind.SPEECH, request, "x").voice
        assertEquals(MediaRequest.MALE, voice("Record a voiceover in a man's voice"))
        assertEquals(MediaRequest.FEMALE, voice("make an audio clip with a calm female voice saying hi"))
        assertEquals("", voice("make an audio clip saying \"the man voice is broken\""))
        assertTrue(MediaIntent.sings("make a pop song with a female singer"))
        assertFalse(MediaIntent.sings("make a song with no vocals"))
        assertFalse(MediaIntent.sings("make calm background music"))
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
