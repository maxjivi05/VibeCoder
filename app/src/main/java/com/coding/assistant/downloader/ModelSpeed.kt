package com.coding.assistant.downloader

import android.content.Context
import com.coding.assistant.net.Web
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

data class Speed(val tokensPerSecond: Double, val measured: Boolean)

@Serializable
data class SpeedProfile(val memoryGbPerSecond: Double = 0.0, val runs: Map<String, Run> = emptyMap(), val npu: Boolean? = null) {
    @Serializable
    data class Run(val tokensPerSecond: Double, val gbPerToken: Double, val typical: Boolean)

    fun speedOf(model: CatalogModel): Speed? {
        runs[model.fileName]?.let { return Speed(it.tokensPerSecond, true) }
        val throughput = observed() ?: (memoryGbPerSecond * USABLE_SHARE).takeIf { it > 0 } ?: return null
        return Speed(throughput / gbPerToken(model), false)
    }

    fun with(model: CatalogModel, tokensPerSecond: Double, typical: Boolean): SpeedProfile {
        val before = runs[model.fileName]?.takeIf { it.typical == typical }?.tokensPerSecond ?: tokensPerSecond
        val smoothed = before + (tokensPerSecond - before) * NEW_RUN_WEIGHT
        return copy(runs = runs + (model.fileName to Run(smoothed, gbPerToken(model), typical)))
    }

    private fun observed(): Double? =
        runs.values.filter { it.typical }.map { it.tokensPerSecond * it.gbPerToken }.sorted().let { it.getOrNull(it.size / 2) }

    companion object {
        private const val USABLE_SHARE = 0.7
        private const val NEW_RUN_WEIGHT = 0.4
        private const val BYTES_PER_PARAMETER = 0.6

        fun gbPerToken(model: CatalogModel): Double {
            val file = model.fileSizeBytes / 1e9
            val active = model.activeBillions * BYTES_PER_PARAMETER
            return (if (active > 0) minOf(file, active) else file).coerceAtLeast(0.05)
        }
    }
}

class ModelSpeed(context: Context) {
    private val prefs = context.getSharedPreferences("model_speed", Context.MODE_PRIVATE)
    private val _profile = MutableStateFlow(load())
    val profile: StateFlow<SpeedProfile> = _profile

    private fun load(): SpeedProfile =
        runCatching { Web.json.decodeFromString<SpeedProfile>(prefs.getString(KEY, null).orEmpty()) }.getOrDefault(SpeedProfile())

    private fun change(edit: (SpeedProfile) -> SpeedProfile) {
        _profile.update(edit)
        prefs.edit().putString(KEY, Web.json.encodeToString(_profile.value)).apply()
    }

    fun setMemorySpeed(gbPerSecond: Double) {
        if (gbPerSecond > 0) change { it.copy(memoryGbPerSecond = gbPerSecond) }
    }

    fun setNpu(present: Boolean) = change { it.copy(npu = present) }

    fun record(model: CatalogModel, tokensPerSecond: Double, typical: Boolean) = change { it.with(model, tokensPerSecond, typical) }

    private companion object {
        const val KEY = "profile"
    }
}
