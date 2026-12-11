package com.phonetts.core.speech

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SentenceChunkIndexTest {
    @Test
    fun severalFramesOfASentenceShareOneSeekPosition() {
        val index = SentenceChunkIndex()
        listOf(0, 0, 0, 1, 1, 2).forEach(index::append)
        assertEquals(0, index.sentenceAt(chunk = 2, available = 6))
        assertEquals(1, index.sentenceAt(chunk = 4, available = 6))
        assertEquals(3, index.firstChunkOf(sentence = 1, available = 6))
        assertEquals(5, index.firstChunkOf(sentence = 2, available = 6))
    }

    @Test
    fun positionBecomesSeekableWhenItsPcmIsRetained() {
        val index = SentenceChunkIndex()
        listOf(0, 0, 1).forEach(index::append)
        assertNull(index.firstChunkOf(sentence = 1, available = 2))
        assertEquals(0, index.sentenceAt(chunk = 2, available = 2))
        assertEquals(2, index.firstChunkOf(sentence = 1, available = 3))
    }
}
