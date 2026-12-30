package com.phonetts.app.ui

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.speech.SpeechPlayer
import com.phonetts.core.audio.AudioSink
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NextTextTest {
    @Test
    fun prepareDuringPlaybackAndReuseAudio() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val model = testDescriptor("queued", "queued")
        val calls = CopyOnWriteArrayList<String>()
        val heard = CopyOnWriteArrayList<Float>()
        val releaseFirst = CountDownLatch(1)
        val engine = object : VoiceEngine by FakeEngine(model.engineId) {
            override fun synthesize(text: String, voiceId: String, params: SynthesisParams) = flow {
                calls.add(text)
                if (text == "Cancel.") kotlinx.coroutines.awaitCancellation()
                emit(FloatArray(1024) { if (text == "First.") 0.2f else 0.4f })
            }
        }
        val sink = object : AudioSink {
            override fun onFormat(sampleRate: Int) = Unit
            override fun onChunk(samples: FloatArray) {
                heard.add(samples.first())
                if (heard.size == 1) check(releaseFirst.await(30, TimeUnit.SECONDS))
            }
            override fun onEnd() = Unit
        }
        graph.engineRegistry.register(engine)
        val reader = TtsViewModel(graph, SpeechPlayer(), sink)
        val store = ViewModelStore().apply { put("reader", reader) }
        fun awaitState(condition: (TtsViewModel.UiState) -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!condition(reader.state.value)) {
                shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
                check(System.nanoTime() < deadline) { "Timed out: ${reader.state.value}, calls=$calls, heard=$heard" }
                Thread.sleep(10)
            }
        }
        try {
            reader.selectModel(model)
            reader.setText("First.")
            reader.play()
            awaitState { it.playing && it.playbackTotalExact && heard.isNotEmpty() }
            reader.generateNext("Cancel.")
            awaitState { calls.contains("Cancel.") }
            reader.cancelNext()
            assertTrue(reader.state.value.playing)
            assertEquals(null, reader.state.value.nextText)
            reader.generateNext("Second.")
            awaitState { it.nextText?.ready == true }
            assertTrue(reader.state.value.playing)
            assertEquals("First.", reader.state.value.text)
            assertEquals(listOf(0.2f), heard)
            releaseFirst.countDown()
            awaitState { it.playbackCompleted }
            reader.playNext()
            awaitState { it.playbackCompleted && heard.size == 2 }
            assertEquals("Second.", reader.state.value.text)
            assertEquals(null, reader.state.value.nextText)
            assertEquals(listOf(0.2f, 0.4f), heard)
            assertEquals(listOf("First.", "Cancel.", "Second."), calls)
        } finally {
            releaseFirst.countDown()
            store.clear()
            runBlocking { graph.engineManager.unloadCurrent() }
            graph.engineRegistry.unregister(engine.id)
        }
    }
}
