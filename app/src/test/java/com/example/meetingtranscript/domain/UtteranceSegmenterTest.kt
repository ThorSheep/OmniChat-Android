package com.example.meetingtranscript.domain

import org.junit.Assert.*
import org.junit.Test

class UtteranceSegmenterTest {
    private val voice = ShortArray(320) { 3000 }
    private val silence = ShortArray(320)

    @Test fun decibelThresholdPreservesTheOldDefaultAndRejectsInvalidSettings() {
        assertEquals(0.02f, AudioThreshold.amplitude(AudioThreshold.defaultDb), 0.000001f)
        assertEquals(AudioThreshold.MIN_DB, AudioThreshold.normalized(-100f), 0f)
        assertEquals(AudioThreshold.MAX_DB, AudioThreshold.normalized(0f), 0f)
        assertEquals(AudioThreshold.defaultDb, AudioThreshold.normalized(Float.NaN), 0f)
        assertEquals(AudioThreshold.defaultDb, AudioThreshold.normalized(Float.POSITIVE_INFINITY), 0f)
        assertEquals(AudioThreshold.MIN_DB, AudioThreshold.levelDb(0f), 0f)
        assertEquals(-20f, AudioThreshold.levelDb(0.1f), 0.001f)
    }

    @Test fun loweringThresholdDetectsQuietSpeechWithoutRecreatingTheSegmenter() {
        val segmenter = UtteranceSegmenter()
        val quietVoice = ShortArray(320) { 400 }
        repeat(20) { assertNull(segmenter.accept(quietVoice)) }
        segmenter.updateThreshold(AudioThreshold.amplitude(-45f))
        repeat(20) { assertNull(segmenter.accept(quietVoice)) }
        val result = requireNotNull(segmenter.finish())
        assertEquals(3200L, result.startSample)
        assertEquals(9600, result.samples.size) // 200 ms pre-roll and 400 ms speech.
    }

    @Test fun raisingThresholdCutsAfterTheNormalSilencePeriodAndKeepsTheNextWordPrefix() {
        val segmenter = UtteranceSegmenter()
        repeat(20) { segmenter.accept(voice) }
        segmenter.updateThreshold(AudioThreshold.amplitude(-10f))
        repeat(34) { assertNull(segmenter.accept(voice)) }
        val first = requireNotNull(segmenter.accept(voice))
        assertEquals(0L, first.startSample)
        assertEquals(9600, first.samples.size) // Original speech plus the protected 200 ms tail.
        repeat(20) { assertNull(segmenter.accept(voice)) }
        segmenter.updateThreshold(AudioThreshold.amplitude(-40f))
        repeat(20) { assertNull(segmenter.accept(voice)) }
        val second = requireNotNull(segmenter.finish())
        assertEquals(20800L, second.startSample)
        assertEquals(9600, second.samples.size)
        assertNull(segmenter.finish())
    }

    @Test fun changingThresholdMidWordDoesNotResetOrDuplicateTheActiveUtterance() {
        val segmenter = UtteranceSegmenter()
        repeat(10) { segmenter.accept(voice) }
        segmenter.updateThreshold(AudioThreshold.amplitude(-40f))
        repeat(10) { segmenter.accept(voice) }
        assertEquals(6400, requireNotNull(segmenter.finish()).samples.size)
        assertNull(segmenter.finish())
    }

    @Test fun silenceAndShortClicksDoNotBecomeUploads() {
        val segmenter = UtteranceSegmenter()
        repeat(100) { assertNull(segmenter.accept(silence)) }
        repeat(7) { assertNull(segmenter.accept(voice)) }
        repeat(35) { assertNull(segmenter.accept(silence)) }
        assertNull(segmenter.finish())
    }

    @Test fun keepsWordStartAndTailAndCutsAfterSevenHundredMilliseconds() {
        val segmenter = UtteranceSegmenter()
        repeat(20) { segmenter.accept(silence) }
        repeat(20) { segmenter.accept(voice) }
        repeat(34) { assertNull(segmenter.accept(silence)) }
        val cut = requireNotNull(segmenter.accept(silence))
        assertEquals(3200L, cut.startSample)
        assertEquals(12800, cut.samples.size)
        assertEquals(6400, cut.samples.count { it == 3000.toShort() })
        assertNull(segmenter.finish())
    }

    @Test fun stopFlushesSpeechAndDoesNotEmitItTwice() {
        val segmenter = UtteranceSegmenter()
        repeat(20) { segmenter.accept(voice) }
        assertEquals(6400, requireNotNull(segmenter.finish()).samples.size)
        assertNull(segmenter.finish())
    }

    @Test fun maximumLengthSplitsContinuousSpeechWithoutDroppingOrRepeatingSamples() {
        val segmenter = UtteranceSegmenter(maximumMs = 1000)
        val segments = mutableListOf<PcmUtterance>()
        repeat(75) { segmenter.accept(voice)?.let(segments::add) }
        segmenter.finish()?.let(segments::add)
        assertEquals(listOf(0L, 16000L), segments.map { it.startSample })
        assertEquals(listOf(16000, 8000), segments.map { it.samples.size })
        assertTrue(segments.flatMap { it.samples.toList() }.all { it == 3000.toShort() })
    }

    @Test fun lowLevelBackgroundDoesNotStartAnUtterance() {
        val segmenter = UtteranceSegmenter()
        repeat(100) { assertNull(segmenter.accept(ShortArray(320) { 100 })) }
        assertNull(segmenter.finish())
    }
}
