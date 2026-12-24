package com.coding.assistant.agent

object MediaIntent {
    private const val MAKE = "create|make|generate|draw|paint|design|render|produce|compose|record|add|give me|need|want"
    private const val NOT_A_FILE =
        "gallery|viewer|player|editor|picker|upload\\w*|loader|slider|carousel|component|app|page|tag|tool|converter|compress\\w*|processing|class|function|" +
            "button|parser|chat|call|library|api|format|field|model|classifier|generator|recogni\\w*|script|program|website|game"
    private val nouns = listOf(
        MediaKind.EFFECT to "sound effects?|sfx|sounds?",
        MediaKind.MUSIC to "music|songs?|soundtracks?|melody|melodies|jingles?",
        MediaKind.SPEECH to "voice[- ]?overs?|narrations?|speech",
        MediaKind.VIDEO to "videos?|video clips?|clips?",
        MediaKind.IMAGE to "images?|pictures?|photos?|illustrations?|drawings?|artwork|wallpapers?|paintings?|textures?",
        MediaKind.EFFECT to "audio",
    ).map { (kind, words) -> kind to Regex("\\b(?:$MAKE)\\b[^.!?\\n]{0,40}?\\b(?:$words)\\b(?!\\s+(?:$NOT_A_FILE)\\b)", RegexOption.IGNORE_CASE) }

    fun of(request: String): MediaKind? = nouns.firstOrNull { (_, words) -> words.containsMatchIn(request) }?.first

    fun reminder(kindName: String): String =
        "The user's request seems to need a new $kindName, and none was made. You can make it: call create_media now with a detailed prompt and a " +
            "file path. If the request does not need one, finish with your answer."
}
