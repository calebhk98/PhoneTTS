package com.phonetts.app.ui

import com.phonetts.app.speech.SentenceFrameIndex
import com.phonetts.app.speech.SentencePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordTimingTest {
    @Test
    fun playbackUsesOutputFramesAndAbsoluteSentenceNumbersAfterSeek() {
        val index = SentenceFrameIndex()
        index.append(7, 500)
        index.append(8, 250)
        assertEquals(SentencePosition(7, 0.5), index.position(250, true))
        assertEquals(SentencePosition(8, 0.0), index.position(500, true))
        assertEquals(SentencePosition(8, 0.5), index.position(625, true))
        assertNull(index.position(750, true))
    }

    @Test
    fun streamingWaitsForSentenceBoundaryAndCombinesChunks() {
        val index = SentenceFrameIndex()
        index.append(0, 300)
        assertEquals(SentencePosition(0, null), index.position(200, false))
        index.append(0, 100)
        index.append(1, 500)
        assertEquals(SentencePosition(0, 0.5), index.position(200, false))
        assertEquals(SentencePosition(1, null), index.position(650, false))
        assertEquals(SentencePosition(1, 0.5), index.position(650, true))
    }

    @Test
    fun punctuationAndWhitespaceAreExcludedAndRepeatedWordsHaveDistinctOffsets() {
        val timing = WordTiming("Go,  go now!")
        assertEquals(0..1, timing.wordAt(0.0))
        assertEquals(5..6, timing.wordAt(0.5))
        assertEquals(8..10, timing.wordAt(0.99))
        assertNull(WordTiming("...").wordAt(0.3))
        assertEquals(3..6, WordTiming("😀 Café!").wordAt(0.3))
    }
}
