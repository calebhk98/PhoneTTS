package com.phonetts.app.speech

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.playback.GenerationNotifier
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import com.phonetts.core.audio.AudioSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderCrashRegressionTest {
    @Test
    fun browseDeclaresPermissionAndCanRegisterNetworkCallback() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val declared =
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.ACCESS_NETWORK_STATE in declared)
        // Simulate Android's install-time grant; Robolectric leaves normal permissions denied.
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_NETWORK_STATE)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {}
        connectivity.registerDefaultNetworkCallback(callback)
        connectivity.unregisterNetworkCallback(callback)
    }

    @Test
    fun readerSpillsAndCleansUpWithLongDocumentModeOff() = checkReaderSpill(false)

    @Test
    fun readerSpillsAndCleansUpWithLongDocumentModeOn() = checkReaderSpill(true)

    @Test
    fun failureAfterPartialAudioRemainsVisibleAndDurable() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PhoneTtsApplication>()
        val graph = app.graph
        val descriptor = testDescriptor("reader-partial", "reader-partial", sampleRate = 100)
        val engine = object : VoiceEngine by FakeEngine(id = descriptor.engineId) {
            override fun synthesize(text: String, voiceId: String, params: SynthesisParams) = flow {
                emit(FloatArray(100) { 0.2f })
                error("native stream returned no audio")
            }
        }
        graph.engineRegistry.register(engine)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ReaderPlaybackController(graph, SpeechPlayer(), owner, GenerationNotifier(app))
        try {
            controller.generateOnly(
                ReaderPlaybackController.Selection(descriptor, "v0", "First. Second.", emptyMap(), false),
                "reader-partial-document", onEngineLoaded = {}, onModelLoaded = {},
            )
            withTimeout(10_000) {
                controller.state.first { it.status?.contains("native stream returned no audio") == true }
            }
            assertTrue(graph.durableErrorLog.entries().any {
                it.subject.orEmpty().contains("reader-partial") &&
                    it.detail.orEmpty().contains("native stream returned no audio")
            })
            assertEquals(1, controller.state.value.sentencesReady)
        } finally {
            controller.abandon(null, null, 1f, null)
            owner.cancel()
            graph.engineManager.unloadCurrent()
            graph.engineRegistry.unregister(engine.id)
        }
    }

    @Test
    fun partialEstimateBecomesExactAndUsesTheAppliedTempo() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PhoneTtsApplication>()
        val graph = app.graph
        val model = testDescriptor("timed-reader", "timed-reader", sampleRate = 1000)
        graph.documentLibrary.add("timed-reader-doc", "First paragraph. Second paragraph.", 1)
        val gate = CompletableDeferred<Unit>()
        val engine = object : VoiceEngine by FakeEngine(model.engineId) {
            override fun synthesize(text: String, voiceId: String, params: SynthesisParams) = flow {
                emit(FloatArray(1000) { 0.2f })
                gate.await()
                emit(FloatArray(1000) { 0.2f })
            }
        }
        val sink = object : AudioSink {
            override fun onFormat(sampleRate: Int) = Unit
            override fun onChunk(samples: FloatArray) = Unit
            override fun onEnd() = Unit
        }
        graph.engineRegistry.register(engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ReaderPlaybackController(graph, SpeechPlayer(), scope, GenerationNotifier(app))
        try {
            controller.playFrom(
                ReaderPlaybackController.Selection(model, "v0", "First paragraph. Second paragraph.", emptyMap(), false),
                0, "timed-reader-doc", sink, onEngineLoaded = {}, onModelLoaded = {}, tempoFactor = 2f,
            )
            val partial = withTimeout(10_000) { controller.state.first { it.bufferedMillis > 0 } }
            assertTrue(partial.generating)
            assertTrue(!partial.playbackTotalExact)
            assertEquals(500L, partial.bufferedMillis)
            gate.complete(Unit)
            val complete = withTimeout(10_000) { controller.state.first { it.playbackTotalExact && it.playbackCompleted } }
            assertEquals(1000L, complete.playbackTotalMillis)
            assertEquals(1000L, complete.playbackElapsedMillis)
            withTimeout(10_000) {
                while (graph.documentLibrary.metaFor("timed-reader-doc")?.lastReadAtMillis == null) delay(25)
            }
            val position = graph.documentMemory.resume("timed-reader-doc")
            assertEquals(0, position?.sentenceIndex)
            assertEquals("v0", position?.voiceId)
        } finally {
            gate.complete(Unit)
            controller.abandon(null, null, 1f, null)
            scope.cancel()
            graph.engineManager.unloadCurrent()
        }
    }

    private fun checkReaderSpill(longDocumentMode: Boolean) =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<PhoneTtsApplication>()
            val graph = app.graph
            val descriptor = testDescriptor("spill-test", "spill-test", sampleRate = 100)
            val chunks = List(14) { FloatArray(1_000) }
            graph.engineRegistry.register(FakeEngine(id = descriptor.engineId, audio = chunks))
            val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val controller = ReaderPlaybackController(graph, SpeechPlayer(), owner, GenerationNotifier(app))
            val existing = app.cacheDir.listFiles().orEmpty().toSet()
            try {
                controller.generateOnly(
                    ReaderPlaybackController.Selection(descriptor, "v0", "Test.", emptyMap(), longDocumentMode),
                    "spill-test-document",
                    onEngineLoaded = {},
                    onModelLoaded = {},
                )
                withTimeout(10_000) {
                    controller.state.first { it.sentencesReady == chunks.size && !it.generating }
                }
                val spill =
                    app.cacheDir.listFiles().orEmpty().filter {
                        it !in existing && it.name.startsWith("phonetts_spill_")
                    }
                assertEquals(1, spill.size)
                assertTrue("audio must spill even with the preference disabled", spill.single().length() > 0)
                controller.abandon(null, null, 1f, null)
                withTimeout(10_000) {
                    while (spill.single().exists()) kotlinx.coroutines.delay(10)
                }
            } finally {
                controller.abandon(null, null, 1f, null)
                owner.cancel()
                graph.engineManager.unloadCurrent()
                graph.engineRegistry.unregister(descriptor.engineId)
            }
        }
}
