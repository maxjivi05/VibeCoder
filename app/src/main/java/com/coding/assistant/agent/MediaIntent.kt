package com.coding.assistant.agent

object MediaIntent {
    private const val MAKE = "create|make|generate|draw|paint|design|render|produce|compose|record|add|give me|need|want"
    private const val NOT_A_FILE =
        "gallery|viewer|player|editor|picker|upload\\w*|loader|slider|carousel|component|app|page|tag|tool|converter|compress\\w*|processing|class|function|" +
            "button|parser|chat|call|library|api|format|field|model|classifier|generator|recogni\\w*|script|program|website|game"
    private const val NOUNS = "sound effects?|sfx|sounds?|music|songs?|soundtracks?|melody|jingles?|raps?|tunes?|voice[- ]?overs?|narrations?|speech|videos?|clips?|" +
        "images?|pictures?|photos?|illustrations?|drawings?|artwork|wallpapers?|paintings?|textures?|posters?|audio|recordings?|voices?|voice (?:message|clip|line)s?|wav|mp3"
    private const val AUDIO = "audio(?: (?:file|clip|track|message|recording)s?)?|sound(?: (?:file|clip)s?)?|recordings?|voices?(?: (?:message|clip|line|file)s?)?|wav(?: files?)?|mp3(?: files?)?|speech|clips?"
    private const val SPEAKS = "(?:say|says|saying|speak|speaks|speaking|read|reads|reading|tell|tells|telling|announce|announces|announcing|greet|greets|greeting|narrates?|narrating)"
    private const val PLAIN = "Write in English. Reply with the description only."
    private val nouns = listOf(
        MediaKind.EFFECT to "sound effects?|sfx|sounds?",
        MediaKind.MUSIC to "music|songs?|soundtracks?|melody|melodies|jingles?|raps?|tunes?",
        MediaKind.SPEECH to "voice[- ]?overs?|narrations?|speech",
        MediaKind.VIDEO to "videos?|video clips?|(?<!audio )(?<!sound )(?<!voice )(?<!music )clips?",
        MediaKind.IMAGE to "images?|pictures?|photos?|illustrations?|drawings?|artwork|wallpapers?|paintings?|textures?|posters?",
        MediaKind.EFFECT to "audio",
    ).map { (kind, words) -> kind to Regex("\\b(?:$MAKE)\\b[^.!?\\n]{0,40}?\\b(?:$words)\\b(?!\\s+(?:$NOT_A_FILE)\\b)", RegexOption.IGNORE_CASE) }

    private const val ALOUD = "^\\W*(?:(?:please|can you|could you)\\W+)*(?:say|speak|narrate|read)\\b.{1,400}\\b(?:out loud|aloud|as (?:an? )?(?:audio|speech|voice))\\b"
    private val aloud = Regex(ALOUD, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val spoken = Regex(
        "\\b(?:$MAKE)\\b[^.!?\\n]{0,40}?\\b(?:$AUDIO)\\b(?!\\s+(?:$NOT_A_FILE)\\b)[^.!?\\n\"“]{0,40}?\\b$SPEAKS\\b|" +
            "\\b(?:$MAKE)\\b[^.!?\\n]{0,40}?\\b(?:$AUDIO)\\b(?!\\s+(?:$NOT_A_FILE)\\b)[^.!?\\n]{0,20}?\\b(?:with the words|of the words)\\b|" +
            "\\b(?:create|make|generate|record|produce|give me)\\b[^.!?\\n]{0,40}?\\bvoices?(?: (?:message|clip|line|file)s?)?\\b(?!\\s+(?:$NOT_A_FILE|input|assistant|search|control|command|recorder)\\b)|" +
            ALOUD,
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val vague = Regex("\\b(?:audio|recordings?|sounds?(?! effects?))\\b", RegexOption.IGNORE_CASE)
    private val exact = Regex("\\b$SPEAKS\\b[^\"“]{0,40}[\"“]([^\"”]+)[\"”]", RegexOption.IGNORE_CASE)
    private val dictated = Regex("\\b$SPEAKS\\b", RegexOption.IGNORE_CASE)

    private const val WHICH_SOUND = "Which of these does this request ask for? speech = a voice saying words, music = a tune or song, " +
        "effect = any other sound. Reply with one word."

    fun needsJudging(request: String): Boolean = of(request) == MediaKind.EFFECT && vague.containsMatchIn(request)

    fun soundKind(answer: String): MediaKind = when {
        Regex("\\b(?:speech|voice)\\b", RegexOption.IGNORE_CASE).containsMatchIn(answer) -> MediaKind.SPEECH
        Regex("\\b(?:music|song|tune)\\b", RegexOption.IGNORE_CASE).containsMatchIn(answer) -> MediaKind.MUSIC
        else -> MediaKind.EFFECT
    }

    fun quotedWords(request: String): String? = exact.find(request)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun needsFacts(kind: MediaKind, request: String): Boolean = when (kind) {
        MediaKind.IMAGE, MediaKind.VIDEO -> true
        MediaKind.SPEECH -> !dictated.containsMatchIn(request)
        else -> false
    }

    fun languageOf(text: String): String = "Which language is this text written in?\n<<<\n${text.take(MAX_SUBJECT)}\n>>>\nReply with its two-letter code only, such as en, es or de."

    fun code(answer: String): String = Regex("\\b[a-z]{2}\\b").findAll(answer.lowercase()).lastOrNull()?.value.orEmpty()

    fun of(request: String): MediaKind? = if (spoken.containsMatchIn(request)) MediaKind.SPEECH else nouns.firstOrNull { (_, words) -> words.containsMatchIn(request) }?.first

    private const val ASKING =
        "^\\W*(?:(?:hey|hi|ok|okay|now|please|can you|could you|would you|will you|i want you to|i'd like you to|go ahead and|i|we)\\W+)*" +
            "(?:$MAKE)\\b\\s*(?:me\\s+|us\\s+)?"
    private val asking = Regex(ASKING, RegexOption.IGNORE_CASE)
    private val opening = Regex(
        "$ASKING(?:(?:a|an|the|some|another|one|new)\\s+)*(?:[\\w-]+\\s+){0,3}?(?:$NOUNS)\\b(?!\\s+(?:$NOT_A_FILE)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val otherWork = Regex(
        "\\b(?:html|css|svg|canvas|javascript|kotlin|python|code|script|component|web ?page|website|landing page|readme)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val nextWork = Regex(
        "\\b(?:and|then)\\s+(?:then\\s+)?(?:add|build|put|use|insert|write|edit|update|change|fix|link|place|set|commit|push)\\b|" +
            "\\b(?:to|in|into) (?:my|the|this|our) (?:\\w+ )?(?:app|game|project|page|site|repo)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val wide = Regex("\\b(?:wide|landscape|banner|desktop wallpaper|header|cover)\\b", RegexOption.IGNORE_CASE)
    private val tall = Regex("\\b(?:tall|portrait|vertical|phone wallpaper|poster)\\b", RegexOption.IGNORE_CASE)
    private val length = Regex("(\\d{1,3})[ -]*(?:s|sec|secs|seconds?)\\b", RegexOption.IGNORE_CASE)

    private val singing = Regex("\\b(?:sing|sings|singing|sung|singers?|vocals?|lyrics|rap|rapper|choir)\\b", RegexOption.IGNORE_CASE)
    private val instrumental = Regex("\\b(?:instrumental|(?:no|without)(?: any)? (?:singing|singers?|vocals?|lyrics|words))\\b", RegexOption.IGNORE_CASE)
    private const val SPEAKER = "(?:'?s)?\\s+(?:\\w+\\s+)?(?:voices?|voice[- ]?overs?|narrat\\w+|speakers?)\\b"
    private val female = Regex("\\b(?:female|woman|girl|lady)$SPEAKER|\\bvoice of an? (?:\\w+ )?(?:woman|girl|lady)\\b", RegexOption.IGNORE_CASE)
    private val male = Regex("\\b(?:male|man|boy|guy)$SPEAKER|\\bvoice of an? (?:\\w+ )?(?:man|boy|guy)\\b", RegexOption.IGNORE_CASE)
    private val quoted = Regex("\"[^\"]*\"|“[^”]*”")

    fun only(request: String): MediaKind? = of(request)?.takeIf { kind ->
        (opening.containsMatchIn(request) || kind == MediaKind.SPEECH && aloud.containsMatchIn(request)) &&
            !nextWork.containsMatchIn(request.replace(quoted, "")) && (kind == MediaKind.SPEECH || !otherWork.containsMatchIn(request))
    }

    fun question(kind: MediaKind, request: String): String = "${quote(request)}\n${ask(kind)}"

    fun lyricsQuestion(request: String): String = "${quote(request)}\n$LYRICS"

    fun soundQuestion(request: String): String = "${quote(request)}\n$WHICH_SOUND"

    fun clean(kind: MediaKind, reply: String): String {
        val text = reply.substringBefore("```").trim()
        return (if (kind == MediaKind.SPEECH) text else text.split(Regex("\\n\\s*\\n")).maxBy { it.length }).trim().trim('"')
    }

    private fun quote(request: String) = "The user asks:\n<<<\n${request.take(MAX_PROMPT)}\n>>>"

    private fun ask(kind: MediaKind): String = when (kind) {
        MediaKind.SPEECH -> "Write the words to be spoken for this request. If the user gave the words, copy them exactly and in the same language, " +
            "unless they want a translation. Otherwise write them in the language the user wants, or the one they write in. " +
            "Reply with the spoken words only: no title, no quotes and nothing about the voice or the file."
        MediaKind.MUSIC -> "Describe the music for this request to a music generator in one paragraph: genre, mood, instruments, singer if there is one, and tempo. Do not write lyrics, parts or times. $PLAIN"
        MediaKind.EFFECT -> "Describe the sound for this request to a sound generator in one or two sentences: source, place and character. $PLAIN"
        MediaKind.VIDEO -> "Describe a clip of a few seconds for this request to a video generator in one paragraph of at most 60 words: one subject, one " +
            "simple movement, the place, the light and how the camera moves. One shot without cuts, and realistic unless the user wants another style. " +
            "It does not know apps or brands, so say what they look like. $PLAIN"
        else -> "Describe the ${kind.name.lowercase()} for this request to a generator in one paragraph of at most 80 words: subject, " +
            "setting, style, light and colours. It does not know apps or brands, so say what they look like, using what you found out. $PLAIN"
    }

    private const val LYRICS = "Write the lyrics for the song in this request, in the language the user wants: one verse of four short lines and " +
        "one chorus of four short lines. Put [verse] and [chorus] on their own lines. Reply with the lyrics only."

    fun sings(request: String): Boolean = singing.containsMatchIn(request) && !instrumental.containsMatchIn(request)

    fun maxChars(kind: MediaKind): Int = if (kind == MediaKind.SPEECH) MAX_SPEECH else MAX_PROMPT

    private fun voice(request: String): String = request.replace(quoted, "").let {
        when {
            female.containsMatchIn(it) -> MediaRequest.FEMALE
            male.containsMatchIn(it) -> MediaRequest.MALE
            else -> ""
        }
    }

    fun request(kind: MediaKind, request: String, prompt: String, lyrics: String = ""): MediaRequest {
        val (width, height) = when {
            kind != MediaKind.IMAGE && kind != MediaKind.VIDEO -> 0 to 0
            wide.containsMatchIn(request) -> 768 to 432
            tall.containsMatchIn(request) -> 432 to 768
            else -> 0 to 0
        }
        val seconds = if (kind == MediaKind.IMAGE || kind == MediaKind.SPEECH) 0 else length.find(request)?.groupValues?.get(1)?.toInt() ?: 0
        val shown = kind == MediaKind.IMAGE || kind == MediaKind.VIDEO
        val full = if (shown) listOf(subject(request), prompt).filter { it.isNotBlank() }.joinToString(". ") else prompt.ifBlank { request }
        return MediaRequest(
            kind, full.take(maxChars(kind)), pathFor(request, kind), width, height, seconds,
            voice = if (kind == MediaKind.SPEECH) voice(request) else "", lyrics = lyrics.take(MAX_PROMPT),
        )
    }

    private fun subject(request: String) = request.replace(asking, "").trim().trimEnd('.', '!', '?').take(MAX_SUBJECT)

    fun shown(request: MediaRequest) = "![${request.prompt.replace(Regex("[\\[\\]\\s]+"), " ").trim()}](${request.path})"

    fun pathFor(text: String, kind: MediaKind): String {
        val words = Regex("[a-z0-9]+").findAll(text.lowercase()).map { it.value }.filterNot { it in FILLER }.take(5).joinToString("-").take(40)
        return "assets/${words.ifEmpty { kind.name.lowercase() }}-${System.currentTimeMillis() / 1000 % 100_000}.${kind.extension}"
    }

    private const val MAX_PROMPT = 1_200
    private const val MAX_SPEECH = 6_000
    private const val MAX_SUBJECT = 400
    private val FILLER = setOf("a", "an", "the", "of", "me", "make", "create", "generate", "draw", "please", "can", "you", "image", "picture", "video", "on", "in")

    fun reminder(kindName: String): String =
        "The user's request seems to need a new $kindName, and none was made. You can make it: call create_media now with a detailed prompt and a " +
            "file path. If the request does not need one, finish with your answer."
}
