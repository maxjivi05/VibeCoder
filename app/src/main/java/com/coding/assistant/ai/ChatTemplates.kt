package com.coding.assistant.ai

object ChatTemplates {
    const val MEDIA_MARKER = "<__media__>"

    private val turnMarkers = listOf(
        "<|user|>", "<|system|>", "<|assistant|>", "<end_of_turn>", "<|im_end|>",
        "<|eot_id|>", "<|endoftext|>", "<turn|>", "<|turn>", "<|tool_response>", "<|return|>",
    )

    fun render(
        architecture: String,
        roles: List<String>,
        contents: List<String>,
        modelTemplate: (List<String>, List<String>) -> String?,
    ): String {
        if (architecture.startsWith("gemma4")) return gemma4(roles, contents)
        return modelTemplate(roles, contents)?.takeIf { it.isNotEmpty() } ?: chatMl(roles, contents)
    }

    private fun gemma4(roles: List<String>, contents: List<String>): String = buildString {
        roles.forEachIndexed { i, role ->
            val name = if (role == "assistant") "model" else role
            append("<|turn>").append(name).append('\n')
            append(contents[i].trim()).append("<turn|>\n")
        }
        append("<|turn>model\n")
    }

    private fun chatMl(roles: List<String>, contents: List<String>): String = buildString {
        roles.forEachIndexed { i, role ->
            append("<|im_start|>").append(role).append('\n')
            append(contents[i].trim()).append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n")
    }

    fun answerStart(architecture: String): String = if (architecture == "gpt-oss") "<|channel|>final<|message|>" else ""

    fun cutAtTurnMarker(text: String): String {
        val cut = turnMarkers.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull()
        return if (cut == null) text else text.substring(0, cut)
    }
}
