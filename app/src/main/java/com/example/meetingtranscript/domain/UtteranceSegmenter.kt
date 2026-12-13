package com.example.meetingtranscript.domain

import kotlin.math.sqrt

data class PcmUtterance(val startSample: Long, val samples: ShortArray)

/** Energy-based segmentation, not speaker identification or a neural speech detector. */
class UtteranceSegmenter(
    private val sampleRate: Int = 16_000,
    private var threshold: Float = 0.02f,
    private val silenceMs: Int = 700,
    private val minimumSpeechMs: Int = 300,
    private val maximumMs: Int = 15_000,
    private val preRollMs: Int = 200,
) {
    init { require(sampleRate in 8000..48000 && threshold > 0 && silenceMs > 0 && minimumSpeechMs > 0 && maximumMs > silenceMs && preRollMs >= 0) }
    private val buffer = ArrayList<Short>()
    private val prefix = ArrayDeque<Short>()
    private var position = 0L
    private var start = 0L
    private var active = false
    private var speechSamples = 0
    private var quietSamples = 0
    var level: Float = 0f
        private set

    /** Called by the capture thread between frames; keeps the active utterance and prefix. */
    fun updateThreshold(value: Float) {
        require(value.isFinite() && value > 0f && value <= 1f)
        threshold = value
    }

    fun accept(samples: ShortArray): PcmUtterance? {
        require(samples.size <= sampleRate / 10) { "Audio frames must not exceed 100 ms" }
        if (samples.isEmpty()) return null
        level = sqrt(samples.sumOf { val v = it.toDouble() / 32768; v * v } / samples.size).toFloat()
        val speech = level >= threshold
        if (!active && speech) {
            active = true
            start = position - prefix.size
            buffer.addAll(prefix)
            prefix.clear()
        }
        position += samples.size
        if (!active) {
            samples.forEach { prefix.addLast(it) }
            while (prefix.size > sampleRate * preRollMs / 1000) prefix.removeFirst()
            return null
        }
        samples.forEach { buffer.add(it) }
        if (speech) { speechSamples += samples.size; quietSamples = 0 } else quietSamples += samples.size
        return if (quietSamples >= sampleRate * silenceMs / 1000 || buffer.size >= sampleRate * maximumMs / 1000) finish() else null
    }

    /** Stop finalizes a short final utterance only when enough actual speech was captured. */
    fun finish(): PcmUtterance? {
        val trim = (quietSamples - sampleRate * 200 / 1000).coerceAtLeast(0)
        val result = if (active && speechSamples >= sampleRate * minimumSpeechMs / 1000)
            PcmUtterance(start, buffer.take(buffer.size - trim).toShortArray()) else null
        buffer.clear(); prefix.clear(); active = false; speechSamples = 0; quietSamples = 0
        return result
    }
}
