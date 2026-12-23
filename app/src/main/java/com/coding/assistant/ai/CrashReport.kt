package com.coding.assistant.ai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.text.DateFormat
import java.util.Date

object CrashReport {
    fun latest(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val exit = manager.getHistoricalProcessExitReasons(context.packageName, 0, HISTORY)
            .firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE } ?: return null
        val trace = runCatching { exit.traceInputStream?.use { describe(it.readBytes()) } }.getOrNull()
        val time = DateFormat.getDateTimeInstance().format(Date(exit.timestamp))
        return listOfNotNull(time, trace?.takeIf { it.isNotBlank() } ?: exit.description).joinToString("\n")
    }

    fun describe(tombstone: ByteArray): String {
        val root = Message(tombstone)
        val crashed = root.number(TID)
        val signal = root.message(SIGNAL)?.text(SIGNAL_NAME)
        val frames = root.messages(THREADS)
            .firstOrNull { it.number(MAP_KEY) == crashed }
            ?.message(MAP_VALUE)?.messages(BACKTRACE).orEmpty()
            .take(MAX_FRAMES)
            .mapIndexed { i, frame ->
                val file = frame.text(FRAME_FILE).substringAfterLast('/')
                "#$i ${"%x".format(frame.number(FRAME_PC))} $file ${frame.text(FRAME_FUNCTION)}".trim()
            }
        return (listOfNotNull(signal, root.text(ABORT_MESSAGE).trim()).filter { it.isNotEmpty() } + frames).joinToString("\n")
    }

    private class Message(bytes: ByteArray) {
        private val numbers = HashMap<Int, Long>()
        private val blocks = HashMap<Int, MutableList<ByteArray>>()

        init {
            var at = 0
            fun varint(): Long {
                var value = 0L
                var shift = 0
                while (at < bytes.size && shift < 64) {
                    val byte = bytes[at++].toLong()
                    value = value or ((byte and 0x7f) shl shift)
                    if (byte and 0x80 == 0L) break
                    shift += 7
                }
                return value
            }
            while (at < bytes.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> numbers[field] = varint()
                    1 -> at += 8
                    2 -> {
                        val size = varint()
                        val end = at + size.coerceIn(0, (bytes.size - at).toLong()).toInt()
                        blocks.getOrPut(field) { ArrayList() } += bytes.copyOfRange(at, end)
                        at = end
                    }
                    5 -> at += 4
                    else -> at = bytes.size
                }
            }
        }

        fun number(field: Int): Long = numbers[field] ?: 0L
        fun text(field: Int): String = blocks[field]?.last()?.decodeToString().orEmpty()
        fun message(field: Int): Message? = blocks[field]?.last()?.let(::Message)
        fun messages(field: Int): List<Message> = blocks[field].orEmpty().map(::Message)
    }

    private const val HISTORY = 16
    private const val MAX_FRAMES = 24
    private const val TID = 6
    private const val SIGNAL = 10
    private const val SIGNAL_NAME = 2
    private const val ABORT_MESSAGE = 14
    private const val THREADS = 16
    private const val MAP_KEY = 1
    private const val MAP_VALUE = 2
    private const val BACKTRACE = 4
    private const val FRAME_PC = 1
    private const val FRAME_FUNCTION = 4
    private const val FRAME_FILE = 6
}
