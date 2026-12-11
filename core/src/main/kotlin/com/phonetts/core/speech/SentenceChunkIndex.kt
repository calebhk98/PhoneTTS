package com.phonetts.core.speech

/** Maps retained PCM chunks back to sentences for streaming engines. */
class SentenceChunkIndex {
    private val sentences = ArrayList<Int>()

    /** Record the position before emitting the corresponding PCM to the retained buffer. */
    @Synchronized
    fun append(sentence: Int) {
        require(sentence >= (sentences.lastOrNull() ?: 0))
        sentences.add(sentence)
    }

    @Synchronized
    fun sentenceAt(
        chunk: Int,
        available: Int,
    ): Int {
        val count = available.coerceAtMost(sentences.size)
        if (count == 0) return 0
        return sentences[chunk.coerceIn(0, count - 1)]
    }

    @Synchronized
    fun firstChunkOf(
        sentence: Int,
        available: Int,
    ): Int? {
        val count = available.coerceAtMost(sentences.size)
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sentences[mid] >= sentence) high = mid else low = mid + 1
        }
        return low.takeIf { it < count && sentences[it] == sentence }
    }
}
