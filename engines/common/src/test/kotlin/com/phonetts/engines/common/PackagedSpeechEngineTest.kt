package com.phonetts.engines.common

import com.phonetts.core.download.Sha256Verifier
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.registry.RuntimeRegistry
import com.phonetts.core.runtime.SpeechAudio
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.core.runtime.SpeechTaskRuntime
import com.phonetts.core.runtime.SpeechTaskSession
import com.phonetts.core.testing.FakePhonemizer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackagedSpeechEngineTest {
    @Test
    fun `known fingerprints survive renaming but reject foreign truncated and ambiguous bundles`() =
        withBundle { bundle ->
            val engine = engine(null)
            assertEquals("Fixture model (INT8)", engine.inspect(bundle)?.descriptor?.displayName)
            val root = java.io.File(checkNotNull(bundle.rootPath))
            root.resolve("foreign.litertlm").writeBytes(ByteArray(MODEL_BYTES.size) { 1 })
            assertNull(engine.inspect(bundle.copy(fileNames = setOf("foreign.litertlm"))))
            root.resolve("duplicate.litertlm").writeBytes(MODEL_BYTES)
            assertNull(engine.inspect(bundle.copy(fileNames = bundle.fileNames + "duplicate.litertlm")))
            root.resolve(MODEL_NAME).writeBytes(MODEL_BYTES.copyOf(MODEL_BYTES.size - 1))
            assertNull(engine.inspect(bundle))
        }

    @Test
    fun `recognition remains available when the native runtime is missing`() =
        runTest {
            withBundle { bundle ->
                val engine = engine(null)
                val descriptor = checkNotNull(engine.inspect(bundle)).descriptor
                assertFailsWith<IllegalStateException> { engine.load(descriptor) }
            }
        }

    @Test
    fun `route the descriptor's delegate and voice through the same sentence indexed audio flow`() =
        runTest {
            withBundle { bundle ->
                val runtime = FixtureRuntime()
                val engine = engine(runtime)
                val descriptor =
                    checkNotNull(engine.inspect(bundle)).descriptor
                        .copy(installedAssetFingerprint = "verified-content")
                engine.load(descriptor)
                val delegate = descriptor.parameters.single()
                val params = SynthesisParams(mapOf(delegate.id to 1f))
                val chunks = engine.synthesize("First sentence. Second sentence.", VOICE.id, params).toList()

                assertEquals(listOf(SpeechDelegate.CPU, SpeechDelegate.GPU), runtime.delegates)
                assertEquals(listOf<String?>("verified-content", "verified-content"), runtime.fingerprints)
                assertEquals(listOf("First sentence.", "Second sentence."), runtime.requests.map { it.first })
                assertTrue(runtime.requests.all { it.second == VOICE.id && it.third == null })
                assertEquals(2, chunks.size)
                engine.unload()
                assertEquals(2, runtime.closes)
            }
        }

    @Test
    fun `empty or invalid PCM fails synthesis`() =
        runTest {
            withBundle { bundle ->
                for (samples in listOf(floatArrayOf(), floatArrayOf(Float.NaN))) {
                    val engine = engine(FixtureRuntime(samples))
                    engine.load(checkNotNull(engine.inspect(bundle)).descriptor)
                    assertFailsWith<IllegalStateException> {
                        engine.synthesize("Speech.", VOICE.id, SynthesisParams.DEFAULT).toList()
                    }
                    engine.unload()
                }
            }
        }

    private fun engine(runtime: FixtureRuntime?): PackagedSpeechEngine =
        PackagedSpeechEngine(
            context = EngineContext(RuntimeRegistry().apply { runtime?.let(::register) }, FakePhonemizer()),
            spec =
                PackagedSpeechSpec(
                    "fixture",
                    "Fixture model",
                    SAMPLE_RATE,
                    listOf(VOICE),
                    listOf(
                        PackagedSpeechVariant(
                            "INT8",
                            MODEL_BYTES.size.toLong(),
                            Sha256Verifier.hashHex(MODEL_BYTES),
                            listOf(SpeechDelegate.CPU, SpeechDelegate.GPU),
                        ),
                    ),
                ),
        )

    private inline fun withBundle(block: (ModelBundle) -> Unit) {
        val root = Files.createTempDirectory("packaged-speech-").toFile()
        try {
            root.resolve(MODEL_NAME).writeBytes(MODEL_BYTES)
            block(ModelBundle("fixture", setOf(MODEL_NAME), rootPath = root.absolutePath))
        } finally {
            root.deleteRecursively()
        }
    }

    private class FixtureRuntime(private val samples: FloatArray = floatArrayOf(0.5f)) : SpeechTaskRuntime {
        override val id = SpeechTaskRuntime.MEDIAPIPE_ID
        val delegates = mutableListOf<SpeechDelegate>()
        val fingerprints = mutableListOf<String?>()
        val requests = mutableListOf<Triple<String, String, String?>>()
        var closes = 0

        override fun isAvailable() = true

        override fun open(
            modelPath: String,
            delegate: SpeechDelegate,
        ): SpeechTaskSession = open(modelPath, delegate, contentFingerprint = null)

        override fun open(
            modelPath: String,
            delegate: SpeechDelegate,
            contentFingerprint: String?,
        ): SpeechTaskSession {
            fingerprints += contentFingerprint
            delegates += delegate
            return object : SpeechTaskSession {
                override val voiceIds = setOf(VOICE.id)

                override suspend fun synthesize(
                    text: String,
                    voiceId: String,
                    locale: String?,
                ): SpeechAudio {
                    requests += Triple(text, voiceId, locale)
                    return SpeechAudio(samples, SAMPLE_RATE)
                }

                override fun close() {
                    closes++
                }
            }
        }
    }

    private companion object {
        const val MODEL_NAME = "renamed.litertlm"
        const val SAMPLE_RATE = 24_000
        val VOICE = Voice("local", "Local", "en-US")
        val MODEL_BYTES = ByteArray(16_384) { 7 }
    }
}
