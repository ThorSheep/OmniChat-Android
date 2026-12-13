package com.example.meetingtranscript.domain

import org.junit.Assert.*
import org.junit.Test

class UtteranceSegmenterTest {
    private val voice = ShortArray(320) { 3000 }
    private val silence = ShortArray(320)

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
