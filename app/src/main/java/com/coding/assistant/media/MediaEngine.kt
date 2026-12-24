package com.coding.assistant.media

object MediaEngine {
    interface Sink {
        fun onProgress(step: Int, steps: Int)
        fun onFrame(index: Int, count: Int, width: Int, height: Int, channels: Int, pixels: ByteArray)
        fun onSound(rate: Int, channels: Int, samples: FloatArray)
        fun onLog(line: ByteArray)
    }

    fun devices(): List<String> = String(nativeDevices(), Charsets.UTF_8).lines().filter { it.isNotBlank() }

    fun generate(options: Map<String, String>, sink: Sink): String {
        val pairs = options.entries.toList()
        return String(
            nativeGenerate(
                Array(pairs.size) { pairs[it].key.toByteArray() }, Array(pairs.size) { pairs[it].value.toByteArray() }, sink,
            ),
            Charsets.UTF_8,
        ).trim()
    }

    private external fun nativeDevices(): ByteArray
    private external fun nativeGenerate(keys: Array<ByteArray>, values: Array<ByteArray>, sink: Sink): ByteArray
}
