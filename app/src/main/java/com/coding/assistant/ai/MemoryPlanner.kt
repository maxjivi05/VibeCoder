package com.coding.assistant.ai

enum class MemoryFit { COMFORTABLE, PAGED, TOO_LARGE }

data class MemoryPlan(
    val fit: MemoryFit,
    val contextTokens: Int,
    val allowNpu: Boolean,
)

object MemoryPlanner {
    private const val MB = 1024L * 1024L
    private const val COMPUTE_OVERHEAD = 640L * MB
    private const val MIN_RESERVE = 768L * MB
    private const val FALLBACK_KV_PER_TOKEN = 160L * 1024L
    private const val CONTEXT_STEP = 1024
    const val MIN_CONTEXT = 4096

    fun contextCeiling(totalRam: Long): Int {
        val gb = totalRam / (1024L * MB)
        return when {
            gb >= 15 -> 16384
            gb >= 11 -> 12288
            gb >= 7 -> 8192
            else -> MIN_CONTEXT
        }
    }

    fun plan(
        modelBytes: Long,
        metadata: GgufMetadata?,
        totalRam: Long,
        availableRam: Long,
        npuAllowed: Boolean,
        contextLimit: Int = 0,
    ): MemoryPlan {
        val perToken = metadata?.kvBytesPerToken?.takeIf { it > 0 } ?: FALLBACK_KV_PER_TOKEN
        val trained = metadata?.trainedContext?.takeIf { it > 0 } ?: Int.MAX_VALUE
        val ceiling = minOf(if (contextLimit > 0) contextLimit else contextCeiling(totalRam), trained)
        val floor = minOf(MIN_CONTEXT, ceiling)
        val reserve = maxOf(MIN_RESERVE, totalRam / 12)

        val residentRoom = availableRam - reserve - COMPUTE_OVERHEAD - modelBytes
        if (residentRoom >= floor * perToken) {
            return MemoryPlan(MemoryFit.COMFORTABLE, contextFor(residentRoom, perToken, floor, ceiling), npuAllowed)
        }

        val pagedRoom = availableRam - reserve - COMPUTE_OVERHEAD
        val fits = modelBytes < totalRam * 9 / 10 && pagedRoom >= floor * perToken
        return MemoryPlan(if (fits) MemoryFit.PAGED else MemoryFit.TOO_LARGE, floor, false)
    }

    private fun contextFor(room: Long, perToken: Long, floor: Int, ceiling: Int): Int {
        val tokens = (room / perToken).coerceAtMost(ceiling.toLong()).toInt()
        return (tokens / CONTEXT_STEP * CONTEXT_STEP).coerceIn(floor, ceiling)
    }
}
