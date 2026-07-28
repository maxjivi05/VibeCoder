package com.coding.assistant.ai

object NpuBridge {
    private var nativeHandle: Long = 0

    fun initialize(modelPath: String, streamer: NpuStreamer): Boolean {
        if (nativeHandle != 0L) return true
        nativeHandle = nativeInit(modelPath, streamer)
        return nativeHandle != 0L
    }

    fun generate(prompt: String) {
        if (nativeHandle != 0L) {
            nativeGenerate(nativeHandle, prompt)
        }
    }

    fun requestCancel() {
        if (nativeHandle != 0L) {
            nativeRequestCancel(nativeHandle)
        }
    }

    fun release() {
        if (nativeHandle != 0L) {
            nativeDestroy(nativeHandle)
            nativeHandle = 0
        }
    }

    private external fun nativeInit(modelPath: String, streamer: NpuStreamer): Long

    private external fun nativeGenerate(ptr: Long, prompt: String)

    private external fun nativeRequestCancel(ptr: Long)

    private external fun nativeDestroy(ptr: Long)
}
