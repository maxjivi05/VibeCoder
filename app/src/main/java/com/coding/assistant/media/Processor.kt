package com.coding.assistant.media

enum class Processor {
    NPU, GPU, CPU;

    fun options(devices: List<String>): Map<String, String>? = when (this) {
        NPU -> devices.named(hexagon)?.let { drawOn(it) + ("vae_direct" to "1") }
        GPU -> devices.named(opencl)?.let(::drawOn)
        CPU -> mapOf("backend" to "cpu")
    }

    fun side(model: MediaModel, ramMb: Int): Int = if (this == NPU && ramMb >= LARGE_PICTURE_RAM_MB) model.npuSide else model.side

    companion object {
        private const val LARGE_PICTURE_RAM_MB = 14_000
        private val hexagon = Regex("^HTP\\d+")
        private val opencl = Regex("^(?:GPUOpenCL|OpenCL)\\d*", RegexOption.IGNORE_CASE)

        private fun drawOn(device: String) = mapOf("backend" to "diffusion=$device,te=cpu,vae=$device")

        private fun List<String>.named(pattern: Regex) = firstNotNullOfOrNull { pattern.find(it)?.value }

        fun order(model: MediaModel, failed: Set<String>, allowNpu: Boolean): List<Processor> = entries.filter {
            val usable = when (it) {
                NPU -> allowNpu && model.npuSide > 0
                GPU -> model.gpu
                CPU -> return@filter true
            }
            usable && key(model, it) !in failed
        }

        fun key(model: MediaModel, processor: Processor) = "${model.id}:${processor.name}"
    }
}
