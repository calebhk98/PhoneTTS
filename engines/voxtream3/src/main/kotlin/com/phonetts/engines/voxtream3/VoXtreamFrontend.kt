package com.phonetts.engines.voxtream3

import com.phonetts.core.text.SegmentedPhonemizer
import com.phonetts.core.text.TextChunker
import kotlinx.serialization.Serializable

/** The extended IPA vocabulary layout in upstream voxtream/utils/dataset/phoneme_vocab.py (MIT). */
@Serializable
internal class PhoneVocabulary(
    val roots: List<String>,
    val stress: Map<String, Int>,
    val tones: List<String>,
    val marks: List<String>,
) {
    private val rootIds by lazy { roots.withIndex().associate { it.value to it.index + FIRST_ROOT } }
    private val toneIds by lazy { tones.withIndex().associate { it.value to it.index + 1 } }
    private val markIds by lazy { marks.withIndex().associate { it.value to it.index + 1 } }

    fun encode(phone: String): LongArray {
        val clean = phone.trim(' ', '.', ',')
        val prefix = clean.firstNotNullOfOrNull { stress[it.toString()] } ?: 0
        val tone = toneOf(clean)
        val attributes = clean.filterNot { it in tone }.mapNotNull(MARKS::get).toSortedSet()
        val base = normalizedBase(clean, tone)
        val root = base.trimEnd('ː')
        if (root.isEmpty()) {
            val bare = clean.filterNot { it.toString() in stress }
            return special(rootIds[bare] ?: UNK)
        }
        val short = halveRepeated(root)
        val id = rootIds[short] ?: return special(UNK)
        val length = if (base.endsWith('ː') || short != root) 1L else 0L
        val fallbackMark = marks.firstOrNull(attributes::contains)
        val markId = markIds[attributes.joinToString("+")] ?: markIds[fallbackMark] ?: 0
        return longArrayOf(id.toLong(), prefix.toLong(), length, 0, 0, (toneIds[tone] ?: 0).toLong(), markId.toLong())
    }

    private fun normalizedBase(
        phone: String,
        tone: String,
    ): String =
        phone.filterNot { it in tone || it in MARKS || it.toString() in stress || it == TIE }
            .replace('g', 'ɡ')
            .replace('ε', 'ɛ')
            .replace(REPEATED_LENGTH, "ː")

    private fun toneOf(phone: String): String {
        if (phone.none { it in TONES }) return ""
        return phone.filter { it in TONES || it == GLOTTAL }
    }

    private tailrec fun halveRepeated(root: String): String {
        val half = root.length / 2
        if (half == 0 || root.length % 2 != 0 || root.take(half) != root.drop(half)) return root
        return halveRepeated(root.take(half))
    }

    companion object {
        const val STREAMS = 7
        const val BOS = 1
        const val EOS = 2
        const val UNK = 3
        const val PROMPT = 4
        const val FIRST_ROOT = 5
        private const val TONES = "˥˦˧˨˩"
        private const val GLOTTAL = 'ˀ'
        private const val TIE = '͡'
        private val REPEATED_LENGTH = Regex("ː+")
        private val MARKS =
            mapOf(
                'ʲ' to "palatalized", 'ʰ' to "aspirated", 'ʷ' to "labialized", 'ˤ' to "pharyngealized",
                'ʼ' to "ejective", GLOTTAL to "glottalized", '̃' to "nasalized",
                '̩' to "syllabic", '̍' to "syllabic",
                '̯' to "non-syllabic", '̥' to "voiceless", '̊' to "voiceless", '̪' to "dental", '̻' to "laminal",
                '̺' to "apical", '̝' to "raised", '͈' to "tense", '̆' to "extra-short",
            )

        fun special(root: Int): LongArray = LongArray(STREAMS).apply { this[0] = root.toLong() }
    }
}

internal class VoXtreamFrontend(private val vocab: PhoneVocabulary, private val phonemizer: SegmentedPhonemizer) {
    fun encode(
        text: String,
        language: String,
    ): List<SpokenPhone> =
        TextChunker.intoSentences(text).flatMapIndexed { index, sentence ->
            encodeSentence(sentence, language).map { SpokenPhone(it, index) }
        }

    private fun encodeSentence(
        sentence: String,
        language: String,
    ): List<LongArray> =
        buildList {
            val normalized = sentence.replace('’', '\'').replace('…', '.').replace(DELIMITERS, ",")
            var cursor = 0
            for (punctuation in PUNCTUATION.findAll(normalized)) {
                appendPhones(normalized.substring(cursor, punctuation.range.first), language)
                lastOrNull()?.set(PUNCT, punctuationId(punctuation.value))
                cursor = punctuation.range.last + 1
            }
            appendPhones(normalized.substring(cursor), language)
        }

    private fun MutableList<LongArray>.appendPhones(
        text: String,
        language: String,
    ) {
        if (text.isBlank()) return
        val words = phonemizer.phonemizeSegmented(text, language).trim().split(WHITESPACE)
        for (word in words) {
            val segments = word.split('|').filter { it.isNotBlank() && it != "_" }
            if (segments.isEmpty()) continue
            segments.mapTo(this, vocab::encode)
            last()[EOW] = 1
        }
    }

    private fun punctuationId(symbols: String): Long =
        when {
            '?' in symbols -> QUESTION
            '!' in symbols -> EXCLAMATION
            '.' in symbols -> 1
            else -> 2
        }

    private companion object {
        const val PUNCT = 3
        const val EOW = 4
        const val QUESTION = 3L
        const val EXCLAMATION = 4L
        val DELIMITERS = Regex("[:;–—]")
        val PUNCTUATION = Regex("[?!]+|(?<!\\d)[.,]+|[.,]+(?!\\d)")
        val WHITESPACE = Regex("\\s+")
    }
}

internal data class SpokenPhone(val tokens: LongArray, val sentenceIndex: Int)
