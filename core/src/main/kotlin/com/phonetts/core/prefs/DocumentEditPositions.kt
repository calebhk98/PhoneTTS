package com.phonetts.core.prefs

import com.phonetts.core.text.TextChunker

/** Preserves unchanged boundary chunks and uniquely identifiable chunks inside an edited region. */
class DocumentEditPositions(previous: String, updated: String) {
    private val before = TextChunker.intoSentences(previous)
    private val after = TextChunker.intoSentences(updated)
    private val prefix = before.zip(after).takeWhile { (a, b) -> a == b }.size
    private val suffix =
        before.drop(prefix).asReversed().zip(after.drop(prefix).asReversed())
            .takeWhile { (a, b) -> a == b }.size
    private val oldCounts = before.groupingBy { it }.eachCount()
    private val newIndices = after.withIndex().groupBy({ it.value }, { it.index })

    operator fun get(index: Int): Int? {
        val text = before.getOrNull(index) ?: return null
        if (index < prefix) return index
        if (index >= before.size - suffix) return index + after.size - before.size
        return newIndices[text]?.singleOrNull()?.takeIf { oldCounts[text] == 1 }
    }
}
