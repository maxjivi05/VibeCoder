package com.coding.assistant.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.*

class VADProcessor(
    private val sampleRate: Int = 16000,
    private val frameMs: Int = 30,
    private val silenceThresholdMs: Long = 500,
    private val energyThresholdDb: Float = 12f,
    private val spectralTiltThreshold: Float = 0.6f,
) {
    companion object {
        const val MIN_SPEECH_FRAMES = 3
    }

    data class VADState(
        val isSpeaking: Boolean = false,
        val currentSpeechDurationMs: Long = 0,
        val energyDb: Float = Float.NEGATIVE_INFINITY,
        val noiseFloorDb: Float = -50f,
        val spectralTilt: Float = 0f,
        val isSilence: Boolean = false,
    )

    private val _state = MutableStateFlow(VADState())
    val state: StateFlow<VADState> = _state

    val frameSize: Int = sampleRate * frameMs / 1000

    // Ring buffer for context (3 seconds)
    private val ringBuffer = RingBuffer(sampleRate * 3)

    private var noiseFloor = -50f
    private var hangoverFrames = 0
    private val hangoverLimit = (silenceThresholdMs / frameMs).toInt().coerceAtLeast(5)
    private var consecutiveSpeechFrames = 0
    private val utteranceBuffer = mutableListOf<Short>()

    private var utteranceCallback: ((ShortArray) -> Unit)? = null

    fun setOnUtteranceReady(callback: (ShortArray) -> Unit) {
        utteranceCallback = callback
    }

    fun processFrame(frame: ShortArray): Boolean {
        if (frame.size != frameSize) return false

        val rms = computeRms(frame)
        val energyDb = if (rms > 1e-10f) 20f * log10(rms) else -80f

        // Adaptive noise floor: fast attack, slow decay
        if (energyDb < noiseFloor) {
            noiseFloor += (energyDb - noiseFloor) * 0.05f
        } else {
            noiseFloor += (energyDb - noiseFloor) * 0.002f
        }
        noiseFloor = noiseFloor.coerceIn(-60f, -20f)

        // Spectral tilt: ratio of low-band (0-4kHz) to total energy
        val tilt = computeSpectralTilt(frame)

        // VAD decision
        val signalToNoise = energyDb - noiseFloor
        val isSpeech = signalToNoise > energyThresholdDb && tilt > spectralTiltThreshold

        if (isSpeech) {
            consecutiveSpeechFrames++
            hangoverFrames = hangoverLimit

            utteranceBuffer.addAll(frame.toList())
            ringBuffer.write(frame)

            _state.value = VADState(
                isSpeaking = true,
                currentSpeechDurationMs = (consecutiveSpeechFrames * frameMs).toLong(),
                energyDb = energyDb,
                noiseFloorDb = noiseFloor,
                spectralTilt = tilt,
                isSilence = false,
            )
        } else {
            if (hangoverFrames > 0) {
                hangoverFrames--
                utteranceBuffer.addAll(frame.toList())
                ringBuffer.write(frame)
            }

            if (hangoverFrames == 0 && consecutiveSpeechFrames >= MIN_SPEECH_FRAMES) {
                val utterance = utteranceBuffer.toShortArray()
                utteranceBuffer.clear()
                consecutiveSpeechFrames = 0
                emitUtterance(utterance)

                _state.value = VADState(
                    isSpeaking = false,
                    currentSpeechDurationMs = 0,
                    energyDb = energyDb,
                    noiseFloorDb = noiseFloor,
                    spectralTilt = tilt,
                    isSilence = true,
                )
            }
        }

        ringBuffer.write(frame)
        return isSpeech
    }

    private fun computeRms(frame: ShortArray): Float {
        var sumSquares = 0.0
        for (sample in frame) {
            val s = sample.toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / frame.size).toFloat()
    }

    private fun computeSpectralTilt(frame: ShortArray): Float {
        val mid = frame.size / 2
        val lowRms = computeRms(frame.copyOfRange(0, mid))
        val highRms = computeRms(frame.copyOfRange(mid, frame.size))
        val total = lowRms + highRms
        return if (total > 1e-10f) lowRms / total else 0.5f
    }

    private fun emitUtterance(audio: ShortArray) {
        utteranceCallback?.invoke(audio)
    }

    fun getRingBuffer(): ShortArray = ringBuffer.readAll()

    fun reset() {
        noiseFloor = -50f
        hangoverFrames = 0
        consecutiveSpeechFrames = 0
        utteranceBuffer.clear()
        ringBuffer.clear()
        _state.value = VADState()
    }

    class RingBuffer(private val capacity: Int) {
        private val buffer = ShortArray(capacity)
        private var writePos = 0
        private var filled = false

        fun write(data: ShortArray) {
            for (sample in data) {
                buffer[writePos] = sample
                writePos = (writePos + 1) % capacity
                if (writePos == 0) filled = true
            }
        }

        fun readAll(): ShortArray {
            return if (filled) {
                val result = ShortArray(capacity)
                val start = writePos
                System.arraycopy(buffer, start, result, 0, capacity - start)
                System.arraycopy(buffer, 0, result, capacity - start, start)
                result
            } else {
                buffer.copyOf(writePos)
            }
        }

        fun clear() {
            writePos = 0
            filled = false
        }
    }
}
