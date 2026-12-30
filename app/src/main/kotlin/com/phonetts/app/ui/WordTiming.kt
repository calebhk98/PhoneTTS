package com.phonetts.app.ui

import java.text.BreakIterator

/** Estimate word boundaries within one measured sentence. Offsets are UTF-16, as in Compose. */
internal class WordTiming(sentence: String) {
    private data class Word(val range: IntRange, val start: Int)

    private val words = mutableListOf<Word>()
    private var total = 0

    init {
        val breaks = BreakIterator.getWordInstance()
        breaks.setText(sentence)
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            val token = sentence.substring(start, end)
            if (token.codePoints().anyMatch { Character.isLetterOrDigit(it) }) {
                words.add(Word(start until end, total))
                // Give short words a minimum duration and bound the influence of long tokens.
                total += 2 + token.codePointCount(0, token.length).coerceAtMost(12)
            } else if (words.isNotEmpty() && token.any { it in ",;:!?…—.，。！？" }) {
                total += 3
            }
            start = end
            end = breaks.next()
        }
    }

    fun wordAt(fraction: Double): IntRange? {
        if (words.isEmpty() || fraction !in 0.0..1.0) return null
        val point = fraction * total
        return words.last { it.start <= point }.range
    }
}
