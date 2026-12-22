package com.coding.assistant.agent.tools

class OutputBuffer(private val headLimit: Int = 48_000, private val tailLimit: Int = 48_000) {
    private val head = StringBuilder()
    private val tail = StringBuilder()
    private var dropped = 0L

    @Synchronized
    fun append(text: String) {
        val room = headLimit - head.length
        if (room > 0) head.append(text, 0, minOf(room, text.length))
        if (text.length > room.coerceAtLeast(0)) tail.append(text, room.coerceAtLeast(0), text.length)
        if (tail.length > tailLimit * 2) trimTail()
    }

    private fun trimTail() {
        val excess = tail.length - tailLimit
        if (excess <= 0) return
        tail.delete(0, excess)
        dropped += excess
    }

    @Synchronized
    fun lastChars(count: Int): String {
        val source = if (tail.isEmpty()) head else tail
        return source.substring(maxOf(0, source.length - count))
    }

    @Synchronized
    override fun toString(): String {
        trimTail()
        val gap = if (dropped > 0) "\n... ($dropped characters omitted) ...\n" else ""
        return "$head$gap$tail"
    }
}
