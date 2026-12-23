package com.coding.assistant.ai

data class ModelOutput(val thinking: String, val answer: String) {
    companion object {
        private data class Block(val open: String, val close: String, val label: String = "")

        private val blocks = listOf(
            Block("<think>", "</think>"),
            Block("<|channel>", "<channel|>", "thought"),
        )

        private const val HARMONY_CHANNEL = "<|channel|>"
        private const val HARMONY_MESSAGE = "<|message|>"
        private val harmonyEnd = listOf("<|end|>", "<|return|>", "<|call|>", "<|start|>")

        fun parse(raw: String): ModelOutput {
            if (raw.contains(HARMONY_CHANNEL)) return parseHarmony(raw)
            val thinking = StringBuilder()
            var rest = raw
            for (block in blocks) {
                while (true) {
                    val open = rest.indexOf(block.open)
                    val close = rest.indexOf(block.close, maxOf(open, 0))
                    if (open < 0) {
                        if (close >= 0) {
                            thinking.appendBlock(rest.substring(0, close), block.label)
                            rest = rest.substring(close + block.close.length)
                        }
                        break
                    }
                    val body = open + block.open.length
                    if (close < 0) {
                        thinking.appendBlock(rest.substring(body), block.label)
                        rest = rest.substring(0, open)
                        break
                    }
                    thinking.appendBlock(rest.substring(body, close), block.label)
                    rest = rest.substring(0, open) + rest.substring(close + block.close.length)
                }
            }
            return ModelOutput(
                thinking.toString().trim(),
                dropPartialMarker(ChatTemplates.cutAtTurnMarker(rest)).trim(),
            )
        }

        private fun StringBuilder.appendBlock(text: String, label: String) {
            val body = text.trim().removePrefix(label).trim()
            if (body.isEmpty()) return
            if (isNotEmpty()) append("\n\n")
            append(body)
        }

        private fun parseHarmony(raw: String): ModelOutput {
            val thinking = StringBuilder()
            val answer = StringBuilder()
            var from = 0
            while (true) {
                val channelAt = raw.indexOf(HARMONY_CHANNEL, from)
                if (channelAt < 0) break
                val messageAt = raw.indexOf(HARMONY_MESSAGE, channelAt)
                if (messageAt < 0) break
                val header = raw.substring(channelAt + HARMONY_CHANNEL.length, messageAt)
                val bodyStart = messageAt + HARMONY_MESSAGE.length
                val bodyEnd = harmonyEnd.mapNotNull { m -> raw.indexOf(m, bodyStart).takeIf { it >= 0 } }
                    .minOrNull() ?: raw.length
                val body = raw.substring(bodyStart, bodyEnd)
                val tool = Regex("""functions\.(\w+)""").find(header)?.groupValues?.get(1)
                when {
                    tool != null -> answer.append("""{"function": "$tool", "args": ${body.trim()}}""")
                    header.trimStart().startsWith("final") -> answer.append(body)
                    else -> thinking.appendBlock(body, "")
                }
                from = bodyEnd
            }
            return ModelOutput(thinking.toString().trim(), answer.toString().trim())
        }

        private fun dropPartialMarker(text: String): String {
            val at = text.lastIndexOf('<')
            if (at < 0 || text.length - at > 12) return text
            val tail = text.substring(at)
            val partial = blocks.any { it.open.startsWith(tail) } || "<turn|>".startsWith(tail) ||
                "<|turn>".startsWith(tail) || "<|im_end|>".startsWith(tail)
            return if (partial) text.substring(0, at) else text
        }
    }
}
