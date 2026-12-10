package com.phonetts.integration

import com.phonetts.core.audio.WavWriter
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.registry.EngineLoader
import com.phonetts.core.registry.EngineManager
import com.phonetts.core.registry.EngineRegistry
import com.phonetts.core.registry.RuntimeRegistry
import com.phonetts.core.resolver.InMemoryOverrideStore
import com.phonetts.core.resolver.Resolver
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.testing.FakePhonemizer
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class RealSupertonicModelTest {
    @Test
    fun `sideload and export real Supertonic speech`() =
        runBlocking {
            val modelDir = System.getenv("PHONETTS_SUPERTONIC_MODEL_DIR")
            assumeTrue(modelDir != null, "Set PHONETTS_SUPERTONIC_MODEL_DIR to the unpacked, pinned export")
            val path = requireNotNull(modelDir)
            val runtimes = RuntimeRegistry().apply { register(JvmOnnxRuntime()) }
            val registry = EngineRegistry().also { EngineLoader.seed(it, EngineContext(runtimes, FakePhonemizer())) }
            val resolver = Resolver(registry.list(), InMemoryOverrideStore()) { error("Supertonic detection failed") }
            val descriptor = resolver.resolve(DirectoryBundleReader().read(path))
            assertEquals("supertonic", descriptor.engineId)

            val manager = EngineManager(registry)
            val loading = TimeSource.Monotonic.markNow()
            manager.switchTo(descriptor.engineId, descriptor)
            val loadSeconds = loading.elapsedNow().inWholeMilliseconds / 1_000.0
            try {
                val engine = checkNotNull(manager.currentEngine)
                val text =
                    "The morning train crossed the river as the sun rose over the city. " +
                        "A light rain began to fall."
                val steps = descriptor.parameters.single { it.id == "steps" }
                val params = SynthesisParams(mapOf(steps.id to 12f))
                var count = 0
                var peak = 0f
                val audio =
                    engine.synthesize(text, descriptor.defaultVoiceId, params).onEach { chunk ->
                        assertTrue(chunk.all { it.isFinite() })
                        count += chunk.size
                        peak = maxOf(peak, chunk.maxOfOrNull { abs(it) } ?: 0f)
                    }
                val output = File(System.getenv("PHONETTS_SUPERTONIC_WAV") ?: "build/verification/supertonic.wav")
                output.absoluteFile.parentFile.mkdirs()
                val synthesis = TimeSource.Monotonic.markNow()
                output.outputStream().use { WavWriter().write(audio, descriptor.sampleRate, it) }
                val seconds = count.toDouble() / descriptor.sampleRate
                assertTrue(seconds > 2.0 && peak > 0.01f)
                val elapsed = synthesis.elapsedNow().inWholeMilliseconds / 1_000.0
                val rss =
                    File("/proc/self/status").takeIf { it.isFile }?.useLines { lines ->
                        lines.firstOrNull { it.startsWith("VmHWM:") }
                    }
                val storage = File(path).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                println(
                    "Supertonic init_s=$loadSeconds export_s=$elapsed audio_s=$seconds " +
                        "rtf=${elapsed / seconds} $rss storage=$storage",
                )
            } finally {
                manager.unloadCurrent()
            }
        }
}
