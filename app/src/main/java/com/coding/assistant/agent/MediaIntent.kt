package com.coding.assistant.agent

object MediaIntent {
    private const val MAKE = "create|make|generate|draw|paint|design|render|produce|compose|record|add|give me|need|want"
    private const val NOT_A_FILE =
        "gallery|viewer|player|editor|picker|upload\\w*|loader|slider|carousel|component|app|page|tag|tool|converter|compress\\w*|processing|class|function|" +
            "button|parser|chat|call|library|api|format|field|model|classifier|generator|recogni\\w*|script|program|website|game"
    private const val NOUNS = "sound effects?|sfx|sounds?|music|songs?|soundtracks?|melody|jingles?|voice[- ]?overs?|narrations?|speech|videos?|clips?|" +
        "images?|pictures?|photos?|illustrations?|drawings?|artwork|wallpapers?|paintings?|textures?|posters?|audio"
    private const val PLAIN = "Write in English. Reply with the description only."
    private val nouns = listOf(
        MediaKind.EFFECT to "sound effects?|sfx|sounds?",
        MediaKind.MUSIC to "music|songs?|soundtracks?|melody|melodies|jingles?",
        MediaKind.SPEECH to "voice[- ]?overs?|narrations?|speech",
        MediaKind.VIDEO to "videos?|video clips?|clips?",
        MediaKind.IMAGE to "images?|pictures?|photos?|illustrations?|drawings?|artwork|wallpapers?|paintings?|textures?|posters?",
        MediaKind.EFFECT to "audio",
    ).map { (kind, words) -> kind to Regex("\\b(?:$MAKE)\\b[^.!?\\n]{0,40}?\\b(?:$words)\\b(?!\\s+(?:$NOT_A_FILE)\\b)", RegexOption.IGNORE_CASE) }

    fun of(request: String): MediaKind? = nouns.firstOrNull { (_, words) -> words.containsMatchIn(request) }?.first

    private const val ASKING =
        "^\\W*(?:(?:hey|hi|ok|okay|now|please|can you|could you|would you|will you|i want you to|i'd like you to|go ahead and)\\W+)*" +
            "(?:$MAKE)\\b\\s*(?:me\\s+|us\\s+)?"
    private val asking = Regex(ASKING, RegexOption.IGNORE_CASE)
    private val opening = Regex(
        "$ASKING(?:(?:a|an|the|some|another|one|new)\\s+)*(?:[\\w-]+\\s+){0,3}?(?:$NOUNS)\\b(?!\\s+(?:$NOT_A_FILE)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val otherWork = Regex(
        "\\b(?:html|css|svg|canvas|javascript|kotlin|python|code|script|component|web ?page|website|landing page|readme)\\b|" +
            "\\b(?:and|then)\\s+(?:then\\s+)?(?:add|build|put|use|insert|write|edit|update|change|fix|link|place|set|commit|push)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val wide = Regex("\\b(?:wide|landscape|banner|desktop wallpaper|header|cover)\\b", RegexOption.IGNORE_CASE)
    private val tall = Regex("\\b(?:tall|portrait|vertical|phone wallpaper|poster)\\b", RegexOption.IGNORE_CASE)
    private val length = Regex("(\\d{1,3})[ -]*(?:s|sec|secs|seconds?)\\b", RegexOption.IGNORE_CASE)

    fun only(request: String): MediaKind? = if (opening.containsMatchIn(request) && !otherWork.containsMatchIn(request)) of(request) else null

    fun question(kind: MediaKind): String = when (kind) {
        MediaKind.SPEECH -> "Write exactly the words that should be spoken for the user's last request, and nothing else."
        MediaKind.MUSIC -> "Describe the music for the user's last request to a music generator in one paragraph: genre, mood, instruments and tempo. $PLAIN"
        MediaKind.EFFECT -> "Describe the sound for the user's last request to a sound generator in one or two sentences: source, place and character. $PLAIN"
        else -> "Describe the ${kind.name.lowercase()} for the user's last request to a generator in one paragraph of at most 80 words: subject, " +
            "setting, style, light and colours. It does not know apps or brands, so say what they look like, using what you found out. $PLAIN"
    }

    fun request(kind: MediaKind, request: String, prompt: String): MediaRequest {
        val (width, height) = when {
            kind != MediaKind.IMAGE && kind != MediaKind.VIDEO -> 0 to 0
            wide.containsMatchIn(request) -> 768 to 432
            tall.containsMatchIn(request) -> 432 to 768
            else -> 0 to 0
        }
        val seconds = if (kind == MediaKind.IMAGE || kind == MediaKind.SPEECH) 0 else length.find(request)?.groupValues?.get(1)?.toInt() ?: 0
        val shown = kind == MediaKind.IMAGE || kind == MediaKind.VIDEO
        val full = if (shown) listOf(subject(request), prompt).filter { it.isNotBlank() }.joinToString(". ") else prompt.ifBlank { request }
        return MediaRequest(kind, full.take(MAX_PROMPT), pathFor(request, kind), width, height, seconds)
    }

    private fun subject(request: String) = request.replace(asking, "").trim().trimEnd('.', '!', '?').take(MAX_SUBJECT)

    fun shown(request: MediaRequest) = "![${request.prompt.replace(Regex("[\\[\\]\\s]+"), " ").trim()}](${request.path})"

    fun pathFor(text: String, kind: MediaKind): String {
        val words = Regex("[a-z0-9]+").findAll(text.lowercase()).map { it.value }.filterNot { it in FILLER }.take(5).joinToString("-").take(40)
        return "assets/${words.ifEmpty { kind.name.lowercase() }}-${System.currentTimeMillis() / 1000 % 100_000}.${kind.extension}"
    }

    private const val MAX_PROMPT = 1_200
    private const val MAX_SUBJECT = 400
    private val FILLER = setOf("a", "an", "the", "of", "me", "make", "create", "generate", "draw", "please", "can", "you", "image", "picture", "video", "on", "in")

    fun reminder(kindName: String): String =
        "The user's request seems to need a new $kindName, and none was made. You can make it: call create_media now with a detailed prompt and a " +
            "file path. If the request does not need one, finish with your answer."
}
