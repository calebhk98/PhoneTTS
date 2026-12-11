package com.phonetts.engines.voxtream3

import com.phonetts.core.engine.EngineContext
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.registry.RuntimeRegistry
import com.phonetts.core.text.SegmentedPhonemizer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class VoXtream3EngineTest {
    @Test
    fun officialGgufsWithoutCodecAndPromptAreRejected() {
        val engine = VoXtream3Provider().create(EngineContext(RuntimeRegistry(), FakePhonemizer))
        val files = BundleLayout.stacks.map { "$it-q8_0.gguf" }.toSet()
        val bundle = ModelBundle("voxtream3", files)
        assertNull(engine.inspect(bundle))
        assertFailsWith<IllegalArgumentException> { engine.forcedMatch(bundle) }
    }

    @Test
    fun frontendKeepsCompoundPhonesAndSentencePositions() {
        val vocab = PhoneVocabulary(listOf("aɪ", "tʃ", "a"), mapOf("ˈ" to 1), emptyList(), emptyList())
        val phones = VoXtreamFrontend(vocab, FakePhonemizer).encode("First. Second?", "en")
        assertContentEquals(intArrayOf(0, 0, 1, 1), phones.map(SpokenPhone::sentenceIndex).toIntArray())
        assertContentEquals(longArrayOf(5, 1, 0, 0, 0, 0, 0), phones[0].tokens)
        assertContentEquals(longArrayOf(6, 0, 0, 1, 1, 0, 0), phones[1].tokens)
        assertContentEquals(longArrayOf(6, 0, 0, 3, 1, 0, 0), phones[3].tokens)
    }

    private object FakePhonemizer : SegmentedPhonemizer {
        override val canSegment = true

        override fun phonemize(
            text: String,
            language: String,
        ): String = error("VoXtream3 needs phone separators")

        override fun phonemizeSegmented(
            text: String,
            language: String,
        ): String = "ˈaɪ|t͡ʃ"
    }
}
