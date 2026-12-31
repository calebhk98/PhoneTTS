package com.phonetts.core.metrics

import com.phonetts.core.audio.InvalidSpeechException
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.model.ModelProblem
import com.phonetts.core.model.ModelResolutionException
import com.phonetts.core.model.ModelSource
import com.phonetts.core.prefs.InMemoryPreferenceStore
import com.phonetts.core.registry.EngineManager
import com.phonetts.core.registry.EngineRegistry
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SynthesisHistoryFlowTest {
    @Test
    fun completedSynthesisAndTypedFailuresPersistBySpeakerAndVariant() =
        runTest {
            val prefs = InMemoryPreferenceStore()
            val benchmarks = BenchmarkHistory(prefs)
            val history = SynthesisHistory(prefs, benchmarks::notifyObservationsChanged) { testScheduler.currentTime }
            val voices = listOf(Voice("a", "Speaker A", "en"), Voice("b", "Speaker B", "ar"))
            val model =
                testDescriptor("local", "engine", voices = voices)
                    .copy(source = ModelSource("account/model", "rev", "first"))
            var synthesisFailure: Throwable? = null
            var stopInGeneration = false
            var invalid = false
            val engine =
                object : VoiceEngine by FakeEngine("engine") {
                    override fun synthesize(
                        text: String,
                        voiceId: String,
                        params: SynthesisParams,
                    ) = flow {
                        if (stopInGeneration) awaitCancellation()
                        synthesisFailure?.let { throw it }
                        emit(if (invalid) floatArrayOf(Float.NaN) else floatArrayOf(0.25f))
                    }
                }
            val registry =
                EngineRegistry().apply {
                    register(engine)
                    register(
                        FakeEngine(
                            "unsupported",
                            loadError =
                                ModelResolutionException(
                                    ModelProblem.UNSUPPORTED_ARCHITECTURE,
                                    "Graph input is unsupported",
                                ),
                        ),
                    )
                }
            val manager = EngineManager(registry, observe = history::record)
            val params = SynthesisParams.ofSpeed(1.2f)
            manager.synthesizeWithPositions(
                model,
                "a",
                "Private document.",
                params,
                operation = SynthesisOperation.READING,
            ).collect()
            assertNull(benchmarks.currentMeasurement(ModelBenchmark.key(model), "device"))
            assertEquals(1, benchmarks.revision.value)
            val first = SynthesisHistory(prefs).evidence(model, "a")
            assertTrue(first.working)
            assertEquals("1.2", first.latestSuccess?.parameters?.get("speed"))
            assertEquals("READING", first.latestSuccess?.operation)
            assertFalse(history.evidence(model, "b").working)
            assertFalse(history.evidence(model.copy(source = model.source?.copy(variant = "second")), "a").working)

            synthesisFailure = UnsupportedSynthesisLanguageException("Locale unavailable")
            assertFailsWith<UnsupportedSynthesisLanguageException> {
                manager.synthesize(model, "b", "Sample.", params).collect()
            }
            val wrongLanguage = SynthesisHistory(prefs).evidence(model, "b").latestFailure
            assertEquals(SynthesisFailure.LANGUAGE, wrongLanguage?.failure)
            assertEquals("ar", wrongLanguage?.language)
            assertFalse(history.evidence(model, "a").latestFailed)

            synthesisFailure = OutOfMemoryError("fixture")
            assertFailsWith<OutOfMemoryError> { manager.synthesize(model, "a", "Sample.", params).collect() }
            val afterFailure = history.evidence(model, "a")
            assertTrue(afterFailure.working)
            assertTrue(afterFailure.latestFailed)
            assertEquals(SynthesisFailure.RESOURCE, afterFailure.latestFailure?.failure)

            synthesisFailure = null
            stopInGeneration = true
            val revision = benchmarks.revision.value
            val job = launch { manager.synthesize(model, "a", "Sample.", params).collect() }
            runCurrent()
            job.cancelAndJoin()
            assertEquals(revision, benchmarks.revision.value)
            assertEquals(afterFailure, history.evidence(model, "a"))

            stopInGeneration = false
            invalid = true
            assertFailsWith<InvalidSpeechException> { manager.synthesize(model, "a", "Sample.", params).collect() }
            assertEquals(SynthesisFailure.INVALID_AUDIO, history.evidence(model, "a").latestFailure?.failure)
            invalid = false
            manager.synthesize(model, "a", "Sample.", params).collect()
            assertFalse(history.evidence(model, "a").latestFailed)

            val unsupported = model.copy(engineId = "unsupported")
            assertFailsWith<ModelResolutionException> {
                manager.synthesize(
                    unsupported,
                    "a",
                    "Sample.",
                    params,
                ).collect()
            }
            assertEquals(SynthesisFailure.ARCHITECTURE, history.evidence(unsupported, "a").latestFailure?.failure)
            assertFalse(history.evidence(unsupported, "a").working)
        }
}
