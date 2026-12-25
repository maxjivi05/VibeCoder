package com.coding.assistant.agent.tools

import com.coding.assistant.agent.AgentTool
import com.coding.assistant.agent.MediaIntent
import com.coding.assistant.agent.MediaKind
import com.coding.assistant.agent.MediaRequest
import com.coding.assistant.agent.TaskKind
import com.coding.assistant.agent.TaskStep
import com.coding.assistant.agent.ToolArgs
import com.coding.assistant.agent.ToolProperty
import com.coding.assistant.agent.ToolResult
import com.coding.assistant.agent.ToolSchema
import com.coding.assistant.agent.ToolWorkspace
import com.coding.assistant.agent.int
import com.coding.assistant.agent.word
import kotlinx.coroutines.flow.update

class CreateMedia(private val workspace: ToolWorkspace, private val kinds: () -> List<MediaKind>) : AgentTool {
    override val name = "create_media"
    override val available: Boolean get() = kinds().isNotEmpty()
    override val description: String
        get() = "Create a new ${kinds().joinToString(" or ", transform = ::nameOf)} file for the project from a description. The app makes it after your " +
            "other work, so use its path right away and go on. Draw simple shapes and icons as SVG or CSS instead."
    override val schema: ToolSchema
        get() = ToolSchema(
            name = name,
            description = description,
            parameters = mapOf(
                "kind" to ToolProperty("string", kinds().joinToString(", ", transform = ::nameOf)),
                "prompt" to ToolProperty("string", "What it should show or sound like, in English and in detail. For speech, the exact words to say"),
                "filePath" to ToolProperty("string", "Where to save it, such as assets/hero.png"),
                "width" to ToolProperty("integer", "Pixels"),
                "height" to ToolProperty("integer", "Pixels"),
                "seconds" to ToolProperty("integer", "Length of a video, music or sound"),
                "language" to ToolProperty("string", "Language code of speech, such as en"),
                "voice" to ToolProperty("string", "Voice for speech: ${MediaRequest.FEMALE} or ${MediaRequest.MALE}"),
                "lyrics" to ToolProperty("string", "Words to sing, only for a song with vocals"),
            ),
            required = listOf("kind", "prompt", "filePath"),
        )

    override suspend fun execute(args: ToolArgs): ToolResult {
        val kind = kindOf(args.word("kind").orEmpty())?.takeIf { it in kinds() }
            ?: return ToolResult.Error("kind must be one of: ${kinds().joinToString(transform = ::nameOf)}")
        val prompt = args.word("prompt") ?: return ToolResult.Error("Missing required arg: prompt")
        val asked = args.word("filePath") ?: return ToolResult.Error("Missing required arg: filePath")
        val path = withExtension(asked, kind)
        if (!workspace.isInsideProject(path)) return ToolResult.Error("$path is outside the project. Use a path inside it.")
        val open = workspace.memory.value.openMedia
        if (open.size >= MAX_OPEN && open.none { it.media?.path == path }) return ToolResult.Error("$MAX_OPEN files are already waiting. Finish your other work first.")
        val request = MediaRequest(
            kind, prompt.take(MediaIntent.maxChars(kind)), path, args.int("width") ?: 0, args.int("height") ?: 0, args.int("seconds") ?: 0, args.word("language").orEmpty(),
            args.word("voice").orEmpty(), args.word("lyrics").orEmpty().take(MediaIntent.maxChars(kind)),
        )
        workspace.memory.update { it.with(TaskStep(path, kind = TaskKind.MEDIA, media = request)) }
        workspace.advance()
        val renamed = if (path == asked) "" else " The file is saved as $path, so use that name."
        return ToolResult.Success("Added to the tasks: $path will be created after your other work.$renamed Go on with the next step.")
    }

    companion object {
        private const val MAX_OPEN = 12

        fun nameOf(kind: MediaKind): String = if (kind == MediaKind.EFFECT) "sound_effect" else kind.name.lowercase()

        fun kindOf(text: String): MediaKind? = when (text.lowercase().replace(Regex("[ -]"), "_")) {
            "image", "picture", "photo", "icon", "texture", "sprite" -> MediaKind.IMAGE
            "video", "clip", "animation" -> MediaKind.VIDEO
            "speech", "voice", "tts", "narration" -> MediaKind.SPEECH
            "music", "song" -> MediaKind.MUSIC
            "sound_effect", "effect", "sound", "sfx" -> MediaKind.EFFECT
            else -> null
        }

        fun withExtension(path: String, kind: MediaKind): String {
            val name = path.substringAfterLast('/')
            val folder = path.removeSuffix(name)
            return "$folder${name.substringBeforeLast('.').ifEmpty { name }}.${kind.extension}"
        }
    }
}
