package com.coding.assistant.media

enum class Processor {
    GPU, CPU;

    fun options(devices: List<String>): Map<String, String>? {
        if (this == CPU) return mapOf("backend" to "cpu")
        val name = devices.firstNotNullOfOrNull { opencl.find(it)?.value } ?: return null
        return mapOf("backend" to "diffusion=$name,te=cpu,vae=$name")
    }

    companion object {
        private val opencl = Regex("^(?:GPUOpenCL|OpenCL)\\d*", RegexOption.IGNORE_CASE)

        fun order(model: MediaModel, failed: Set<String>): List<Processor> =
            entries.filter { it == CPU || model.gpu && key(model, it) !in failed }

        fun key(model: MediaModel, processor: Processor) = "${model.id}:${processor.name}"
    }
}
