package com.phonetts.core.speech

import com.phonetts.core.audio.AudioSink
import com.phonetts.core.registry.EngineManager
import com.phonetts.core.registry.EngineRegistry
import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechLanesTest {
    @Test
    fun cachedAPlaysWhileBGeneratesAndBothLanesSerializeTheirOwnWork() =
        runTest {
            val registry =
                EngineRegistry().apply {
                    register(FakeEngine("first"))
                    register(FakeEngine("second"))
                }
            val engine = EngineManager(registry)
            val player = PlaybackLane()
            val releaseA = CompletableDeferred<Unit>()
            val releaseB = CompletableDeferred<Unit>()
            val played = mutableListOf<String>()
            val inference = mutableListOf<String>()
            val turns = mutableListOf<InferencePhase>()
            val a = testDescriptor("a", "first")
            val b = testDescriptor("b", "second")
            engine.withInference(a, "voice") { inference += "a" }
            launch {
                player.play(player.newRun({}, { _, _ -> }), SilentSink) { sink ->
                    sink.onFormat(a.sampleRate)
                    played += "a"
                    releaseA.await()
                }
            }
            launch {
                engine.withInference(b, "voice") {
                    inference += "b"
                    releaseB.await()
                }
            }
            launch {
                engine.withInference(a, "voice", turns::add) { inference += "c" }
            }
            launch {
                player.play(player.newRun({}, { _, _ -> }), SilentSink) { sink ->
                    sink.onFormat(b.sampleRate)
                    played += "b"
                }
            }
            runCurrent()
            assertEquals(listOf("a", "b"), inference)
            assertEquals(listOf("a"), played)
            assertEquals(listOf(InferencePhase.QUEUED), turns)
            releaseB.complete(Unit)
            runCurrent()
            assertEquals(listOf("a", "b", "c"), inference)
            assertEquals(listOf("a"), played)
            releaseA.complete(Unit)
            runCurrent()
            assertEquals(listOf("a", "b"), played)
        }

    @Test
    fun cancellingKeepsTheEngineLeasedThroughCleanup() =
        runTest {
            val engineA = FakeEngine("first")
            val engineB = FakeEngine("second")
            val manager =
                EngineManager(
                    EngineRegistry().apply {
                        register(engineA)
                        register(engineB)
                    },
                )
            val cleanup = CompletableDeferred<Unit>()
            val a =
                launch {
                    manager.withInference(testDescriptor("a", "first"), "voice") {
                        try {
                            CompletableDeferred<Unit>().await()
                        } finally {
                            withContext(NonCancellable) { cleanup.await() }
                        }
                    }
                }
            var startedB = false
            runCurrent()
            a.cancel()
            launch { manager.withInference(testDescriptor("b", "second"), "voice") { startedB = true } }
            runCurrent()
            assertFalse(startedB)
            assertEquals(0, engineA.unloadCount)
            cleanup.complete(Unit)
            runCurrent()
            assertTrue(startedB)
            assertEquals(1, engineA.unloadCount)
        }

    @Test
    fun queuedCancellationCannotStartOrStopTheNextOwnersHardware() =
        runTest {
            val lane = PlaybackLane()
            val releaseA = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val runA = lane.newRun({ events += "stop A" }) { phase, _ -> events += "$phase A" }
            val runB = lane.newRun({ events += "stop B" }) { phase, _ -> events += "$phase B" }
            launch {
                lane.play(runA, SilentSink) {
                    it.onFormat(24000)
                    releaseA.await()
                }
            }
            val queued =
                launch {
                    lane.play(runB, SilentSink) { it.onFormat(24000) }
                }
            runCurrent()
            queued.cancel()
            runB.stop()
            releaseA.complete(Unit)
            runCurrent()
            assertEquals(listOf("QUEUED A", "PLAYING A", "QUEUED B", "CANCELLED B", "COMPLETED A", "stop A"), events)
        }

    private object SilentSink : AudioSink {
        override fun onFormat(sampleRate: Int) = Unit

        override fun onChunk(samples: FloatArray) = Unit

        override fun onEnd() = Unit
    }
}
