package com.phonetts.integration

import com.phonetts.core.audio.WavWriter
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.registry.RuntimeRegistry
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.text.SegmentedPhonemizer
import com.phonetts.engines.voxtream3.VoXtream3Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Opt-in smoke test and benchmark for an already-prepared, local Q8_0 bundle. */
class RealVoXtream3Test {
    @Test
    fun synthesizeWithRealWeights() {
        val configured = System.getenv("PHONETTS_VOXTREAM_BUNDLE")
        assumeTrue(configured != null, "set PHONETTS_VOXTREAM_BUNDLE to run the real-weight test")
        val path = checkNotNull(configured)
        val result = File(checkNotNull(System.getenv("PHONETTS_VOXTREAM_RESULTS"))).apply { mkdirs() }
        val runtimes = RuntimeRegistry().apply { register(JvmOnnxRuntime()) }
        val context = EngineContext(runtimes, CommandLineSegmenter())
        val engine = VoXtream3Provider().create(context)
        val bundle = DirectoryBundleReader().read(path)
        val descriptor = engine.forcedMatch(bundle).descriptor
        assertNotNull(engine.inspect(bundle))
        runBlocking {
            val load = TimeSource.Monotonic.markNow()
            engine.load(descriptor)
            val log = File(result, "metrics.txt")
            log.writeText("load=${load.elapsedNow()}\n")
            try {
                val voice = descriptor.defaultVoiceId
                for ((name, speed) in listOf("short" to 1f, "slow" to 0.5f, "fast" to 1.5f, "repeat" to 1f)) {
                    measure(engine, descriptor, result, name, TEXT, voice, speed)
                }
                // first() cancels the producer. The next call must start with a fresh stream.
                assertTrue(engine.synthesize(TEXT, voice, 1f).first().isNotEmpty())
                measure(engine, descriptor, result, "after-cancel", TEXT, voice, 1f)
                val longText = System.getenv("PHONETTS_VOXTREAM_LONG_TEXT")?.let { File(it).readText() }
                if (longText != null) measure(engine, descriptor, result, "long", longText, voice, 1f)
            } finally {
                engine.unload()
            }
            log.appendText("after_unload=${linuxMemory("VmRSS:")}\n")
            engine.load(descriptor)
            try {
                measure(engine, descriptor, result, "reloaded", TEXT, descriptor.voices.last().id, 1f)
            } finally {
                engine.unload()
            }
        }
    }

    private suspend fun measure(
        engine: VoiceEngine,
        descriptor: ModelDescriptor,
        result: File,
        name: String,
        text: String,
        voice: String,
        speed: Float,
    ) {
        val start = TimeSource.Monotonic.markNow()
        var firstMs = 0L
        var samples = 0L
        val flow =
            engine.synthesize(text, voice, speed).onEach { frame ->
                if (samples == 0L) firstMs = start.elapsedNow().inWholeMilliseconds
                samples += frame.size
                assertTrue(frame.all(Float::isFinite))
            }
        File(result, "$name.wav").outputStream().use { WavWriter().write(flow, descriptor.sampleRate, it) }
        val elapsed = start.elapsedNow().inWholeMilliseconds
        val audioSeconds = samples.toDouble() / descriptor.sampleRate
        assertTrue(audioSeconds >= 1.0)
        val peak = linuxMemory("VmHWM:")
        val rtf = elapsed / (1000 * audioSeconds)
        File(result, "metrics.txt").appendText(
            "$name audio_s=$audioSeconds first_ms=$firstMs wall_ms=$elapsed rtf=$rtf peak=$peak\n",
        )
    }

    private fun linuxMemory(field: String): String? =
        File("/proc/self/status").takeIf { it.canRead() }?.useLines { lines ->
            lines.firstOrNull { it.startsWith(field) }
        }

    private class CommandLineSegmenter : SegmentedPhonemizer {
        override val canSegment = true

        override fun phonemize(
            text: String,
            language: String,
        ): String = phonemizeSegmented(text, language)

        override fun phonemizeSegmented(
            text: String,
            language: String,
        ): String {
            val bin = System.getenv("PHONETTS_VOXTREAM_ESPEAK") ?: "espeak-ng"
            val voice = if (language == "en") "en-us" else language
            val process = ProcessBuilder(bin, "-q", "--ipa=1", "--sep=|", "-v", voice, text).start()
            val ipa = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { process.errorStream.bufferedReader().use { it.readText() } }
            return ipa
        }
    }

    private companion object {
        const val TEXT =
            "The first train arrived just before sunrise. Its windows reflected the quiet lights of the station."
    }
}
