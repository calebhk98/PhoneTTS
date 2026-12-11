package com.phonetts.engines.voxtream3

/** Bounded phoneme look-ahead with a rolling history, independent of the audio KV window. */
internal class PhoneRows(
    private val model: VoXtreamModel,
    val promptLength: Int,
    private val text: List<SpokenPhone>,
    language: String,
) {
    private val rows =
        listOf(PhoneVocabulary.special(PhoneVocabulary.BOS)) +
            List(promptLength - 1) { PhoneVocabulary.special(PhoneVocabulary.PROMPT) } +
            text.map(SpokenPhone::tokens) + listOf(PhoneVocabulary.special(PhoneVocabulary.EOS))
    val lastIndex = rows.lastIndex
    private val languages = longArrayOf((model.dims.languages.indexOf(language) + 1).toLong(), 0).tensor()
    private val width = model.dims.width
    private var start = 0
    private var end = 0
    private var stride = 0
    private lateinit var encoded: FloatArray

    fun sentence(row: Int): Int = text[(row - promptLength).coerceIn(0, text.lastIndex)].sentenceIndex

    fun prompt(): FloatArray {
        val output = FloatArray(2 * promptLength * width)
        for (row in 0 until promptLength) {
            val doubled = pair(row, row)
            doubled.copyInto(output, row * width, 0, width)
            doubled.copyInto(output, (promptLength + row) * width, width, 2 * width)
        }
        return output
    }

    fun pair(
        first: Int,
        last: Int,
    ): FloatArray {
        if (first < start || last >= end) encode(first, last)
        val a = (first - start) * width
        val b = (last - start) * width
        return FloatArray(width * 2) { index ->
            val lane = if (index < width) index else stride + index - width
            encoded[a + lane] + encoded[b + lane]
        }
    }

    private fun encode(
        first: Int,
        last: Int,
    ) {
        val streamWidth = PhoneVocabulary.STREAMS
        start = (first - model.dims.phoneWindow).coerceAtLeast(0)
        end = (last + BLOCK).coerceAtMost(rows.size)
        val stop = (end + LOOKAHEAD_LAYERS * model.dims.lookAhead).coerceAtMost(rows.size)
        val count = stop - start
        stride = count * width
        val tokens = LongArray(2 * count * streamWidth)
        for (position in 0 until count) {
            val row = rows[start + position]
            row.copyInto(tokens, position * streamWidth)
            val offset = (count + position) * streamWidth
            if (start + position < promptLength) {
                row.copyInto(
                    tokens,
                    offset,
                )
            } else {
                tokens[offset] = PhoneVocabulary.UNK.toLong()
            }
        }
        encoded =
            model.graph(
                "phone",
                "phones" to tokens.tensor(2, count, streamWidth),
                "languages" to languages,
            ).floats("encoded")
    }

    private companion object {
        const val BLOCK = 128
        const val LOOKAHEAD_LAYERS = 6
    }
}
