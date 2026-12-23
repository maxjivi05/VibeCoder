package com.coding.assistant.agent

class CompactionTiming(private val readSpeed: () -> Float = { 0f }) {
    private val growth = ArrayDeque<Int>()
    private var last = 0
    private var doneSteps = 0

    fun due(used: Int, budget: Int, done: Int = doneSteps): Boolean {
        if (used > last && last > 0) {
            growth.addLast(used - last)
            if (growth.size > REMEMBERED) growth.removeFirst()
        }
        last = used
        val stepFinished = done > doneSteps
        doneSteps = done
        return used + nextStep(budget) > budget || (stepFinished && used > budget * AT_A_BREAK)
    }

    fun worthItWhileIdle(used: Int, budget: Int): Boolean = used > budget * AT_A_BREAK

    fun compacted(used: Int) {
        last = used
    }

    fun nextStep(budget: Int): Int = (growth.maxOrNull() ?: 0).coerceIn((budget * LEAST).toInt(), (budget * MOST).toInt())

    fun keep(budget: Int, fixed: Int): Int {
        val room = (budget * TARGET).toInt() - fixed
        val readable = readSpeed().takeIf { it > 0 }?.let { (it * READ_SECONDS).toInt() } ?: Int.MAX_VALUE
        return minOf(room, readable).coerceIn((budget * KEEP_LEAST).toInt(), (budget * KEEP_MOST).toInt())
    }

    private companion object {
        const val REMEMBERED = 6
        const val LEAST = 0.05f
        const val MOST = 0.25f
        const val AT_A_BREAK = 0.7f
        const val TARGET = 0.5f
        const val KEEP_LEAST = 0.08f
        const val KEEP_MOST = 0.35f
        const val READ_SECONDS = 40
    }
}
