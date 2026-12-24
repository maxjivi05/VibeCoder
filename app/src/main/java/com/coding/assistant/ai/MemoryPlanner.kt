package com.coding.assistant.ai

enum class MemoryFit { COMFORTABLE, TIGHT, PAGED, TOO_LARGE }

data class MemoryPlan(
    val fit: MemoryFit,
    val contextTokens: Int,
    val npuLayers: Int,
) {
    val allowNpu: Boolean get() = npuLayers != 0
}

object MemoryPlanner {
    private const val MB = 1024L * 1024L
    private const val COMPUTE_OVERHEAD = 640L * MB
    private const val MIN_RESERVE = 768L * MB
    private const val FALLBACK_KV_PER_TOKEN = 160L * 1024L
    private const val CONTEXT_STEP = 1024
    private const val RECLAIMABLE_PERCENT = 65
    private const val MIN_SHARED_LAYERS_PERCENT = 25
    private const val APP_SHARE_PERCENT = 50
    private const val TIGHT_CONTEXT = 8192
    private const val LONG_CONTEXT = 32768
    private const val LONG_CONTEXT_RAM_SHARE = 24
    const val MIN_CONTEXT = 4096
    const val ALL_LAYERS = -1

    fun contextCeiling(totalRam: Long): Int {
        val gb = totalRam / (1024L * MB)
        return when {
            gb >= 14 -> 16384
            gb >= 10 -> 12288
            gb >= 6 -> 8192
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
        val affordable = if (npuAllowed) minOf(LONG_CONTEXT.toLong(), totalRam / LONG_CONTEXT_RAM_SHARE / perToken).toInt() else 0
        val ceiling = minOf(if (contextLimit > 0) contextLimit else maxOf(contextCeiling(totalRam), affordable), trained)
        val floor = minOf(MIN_CONTEXT, ceiling)
        val reserve = maxOf(MIN_RESERVE, totalRam / 12)

        val residentRoom = availableRam - reserve - COMPUTE_OVERHEAD - modelBytes
        val comfortable = if (residentRoom < floor * perToken) null
        else MemoryPlan(MemoryFit.COMFORTABLE, contextFor(residentRoom, perToken, floor, ceiling), if (npuAllowed) ALL_LAYERS else 0)

        val npuRoom = if (npuAllowed) maxOf(availableRam - reserve, totalRam * RECLAIMABLE_PERCENT / 100) - COMPUTE_OVERHEAD else 0L
        val npuContextRoom = npuRoom - modelBytes
        if (npuContextRoom >= floor * perToken) {
            val withinShare = ((totalRam * APP_SHARE_PERCENT / 100 - COMPUTE_OVERHEAD - modelBytes) / perToken).coerceIn(0, ceiling.toLong()).toInt()
            val tightCeiling = maxOf(floor, minOf(ceiling, maxOf(TIGHT_CONTEXT, affordable, withinShare)))
            val tight = MemoryPlan(MemoryFit.TIGHT, contextFor(npuContextRoom, perToken, floor, tightCeiling), ALL_LAYERS)
            return if (comfortable != null && comfortable.contextTokens >= tight.contextTokens) comfortable else tight
        }
        if (comfortable != null) return comfortable

        val pagedRoom = availableRam - reserve - COMPUTE_OVERHEAD
        val fits = modelBytes < totalRam * 9 / 10 && pagedRoom >= floor * perToken
        if (!fits) return MemoryPlan(MemoryFit.TOO_LARGE, floor, 0)
        return MemoryPlan(MemoryFit.PAGED, floor, sharedLayers(npuRoom - floor * perToken, modelBytes, metadata?.layers ?: 0))
    }

    private fun sharedLayers(room: Long, modelBytes: Long, layers: Int): Int {
        if (room <= 0 || layers <= 0) return 0
        val count = (room * layers / modelBytes).toInt().coerceAtMost(layers)
        return if (count * 100 >= layers * MIN_SHARED_LAYERS_PERCENT) count else 0
    }

    private fun contextFor(room: Long, perToken: Long, floor: Int, ceiling: Int): Int {
        val tokens = (room / perToken).coerceAtMost(ceiling.toLong()).toInt()
        return (tokens / CONTEXT_STEP * CONTEXT_STEP).coerceIn(floor, ceiling)
    }
}
