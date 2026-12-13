package com.phonetts.app.ui

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.benchmark.BenchmarkScreen
import com.phonetts.app.benchmark.BenchmarkViewModel
import com.phonetts.app.compare.CompareScreen
import com.phonetts.app.compare.CompareViewModel
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.metrics.BenchmarkProfile
import com.phonetts.core.metrics.BenchmarkRecord
import com.phonetts.core.metrics.ModelBenchmark
import com.phonetts.core.metrics.SynthesisFailure
import com.phonetts.core.metrics.SynthesisOperation
import com.phonetts.app.PrefsPreferenceStore
import com.phonetts.core.metrics.SynthesisHistory
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.model.ModelSource
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-mdpi")
class BenchmarkWorkflowTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test
    fun selectedFailedOnlyAndUntestedActionsPersistTheirActualSamplesAndExportIdentity() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val en = model("english", "en-US")
        val ar = model("arabic", "ar")
        val ja = model("japanese", "jpn")
        val unknown = model("unknown", "und")
        val multi = model("multilingual", "en").let {
            it.copy(parameters = it.parameters + ModelParameter(
                "language", "Language", ModelParameter.Kind.CHOICE, choices = listOf("en", "ja"),
                default = 1f,
            ))
        }
        val models = listOf(en, ar, ja, multi, unknown)
        models.forEach(graph.catalog::add)
        val engine = BenchmarkEngine()
        engine.failed = setOf(ar.modelId)
        graph.engineRegistry.register(engine)
        val legacy = BenchmarkRecord("model-benchmark-v2:legacy", graph.deviceName, 1, 0.22)
        graph.benchmarkHistory.record(legacy)
        val vm = BenchmarkViewModel(graph)
        val store = ViewModelStore().apply { put("benchmark", vm) }
        try {
            lateinit var clipboard: ClipboardManager
            compose.setContent {
                clipboard = LocalClipboardManager.current
                PhoneTtsTheme { BenchmarkScreen(vm) }
            }
            click("Choose models")
            click("Shared name · english")
            click("Shared name · arabic")
            click("Run selected (2)")
            waitFor { !vm.state.value.running && engine.calls.size == 2 }
            assertEquals(listOf("english", "arabic"), engine.calls.map { it.model })
            assertEquals(BenchmarkProfile.ENGLISH, engine.calls[0].text)
            val arInput = engine.calls[1].text
            assertTrue(arInput.any { it in '\u0600'..'\u06ff' })
            assertEquals(SynthesisFailure.INVALID_AUDIO, graph.benchmarkHistory.failureTest(ModelBenchmark.key(ar), graph.deviceName)?.failure)
            click("Copy results")
            val exported = compose.runOnIdle { clipboard.getText()?.text.orEmpty() }
            assertTrue(exported.contains("account/shared"))
            assertTrue(exported.contains("fixture · english"))
            assertTrue(exported.contains("fixture · arabic"))
            assertTrue(exported.contains("Invalid audio"))

            engine.failed = emptySet()
            click("Retest failed models")
            waitFor { !vm.state.value.running && engine.calls.size == 3 }
            assertEquals("arabic", engine.calls.last().model)
            assertEquals("v2/ar/matched", graph.benchmarkHistory.currentMeasurement(ModelBenchmark.key(ar), graph.deviceName)?.test?.profile)

            click("Benchmark untested")
            waitFor { !vm.state.value.running && engine.calls.size == 6 }
            val remaining = engine.calls.takeLast(3).associateBy { it.model }
            assertTrue(remaining.getValue("japanese").text.any { it in '\u3040'..'\u30ff' })
            assertEquals(1f, remaining.getValue("multilingual").languageSetting)
            assertEquals(remaining.getValue("japanese").text, remaining.getValue("multilingual").text)
            assertEquals(BenchmarkProfile.ENGLISH, remaining.getValue("unknown").text)
            assertEquals("v2/en/unknown-locale", graph.benchmarkHistory.currentMeasurement(ModelBenchmark.key(unknown), graph.deviceName)?.test?.profile)
            assertEquals(listOf(legacy), graph.benchmarkHistory.history(legacy.engineId, legacy.device))
        } finally {
            store.clear()
        }
    }

    @Test
    fun cancellationWaitsForCleanupAndPreservesCompletedRowsBeforeRestart() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val models = listOf(model("first", "en"), model("second", "ar"), model("third", "ja"))
        models.forEach(graph.catalog::add)
        val engine = BenchmarkEngine()
        val stopGate = CompletableDeferred<Unit>()
        engine.blocked = "second" to stopGate
        graph.engineRegistry.register(engine)
        val vm = BenchmarkViewModel(graph)
        val store = ViewModelStore().apply { put("benchmark", vm) }
        try {
            compose.setContent { PhoneTtsTheme { BenchmarkScreen(vm) } }
            click("Benchmark all")
            waitFor { engine.calls.size == 2 }
            click("Cancel")
            compose.onNodeWithText("Stopping…").assertExists()
            assertTrue(vm.state.value.running)
            assertEquals(listOf("first"), vm.state.value.rows.map { it.modelId })
            stopGate.complete(Unit)
            waitFor { !vm.state.value.running }
            compose.onNodeWithText("Benchmark cancelled").assertExists()
            assertEquals(listOf("first", "second"), engine.calls.map { it.model })
            assertNull(graph.benchmarkHistory.failureTimestamp(ModelBenchmark.key(models[1]), graph.deviceName))
            assertNotNull(graph.benchmarkHistory.currentMeasurement(ModelBenchmark.key(models[0]), graph.deviceName))
            assertNull(graph.engineManager.currentEngine)

            engine.blocked = null
            click("Benchmark untested")
            waitFor { !vm.state.value.running && engine.calls.size == 4 }
            assertEquals(listOf("second", "third"), engine.calls.takeLast(2).map { it.model })
            assertEquals(3, vm.state.value.rows.count { it.ok })
        } finally {
            stopGate.complete(Unit)
            store.clear()
        }
    }

    @Test
    fun realBenchmarkFailureAndRetestChangeEligibilityInTournamentPicker() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val model = model("fast", "en")
        graph.catalog.add(model)
        val engine = BenchmarkEngine()
        graph.engineRegistry.register(engine)
        val vm = BenchmarkViewModel(graph)
        val compare = CompareViewModel(graph, "Tournament text")
        val store = ViewModelStore().apply {
            put("benchmark", vm)
            put("compare", compare)
        }
        val showBenchmarks = mutableStateOf(true)
        try {
            compose.setContent {
                PhoneTtsTheme { if (showBenchmarks.value) BenchmarkScreen(vm) else CompareScreen(compare) }
            }
            click("Benchmark untested")
            waitFor { !vm.state.value.running && vm.state.value.rows.singleOrNull()?.ok == true }
            val key = ModelBenchmark.key(model)
            val passed = graph.benchmarkHistory.currentMeasurement(key, graph.deviceName)
            assertTrue(passed!!.realTimeFactor < 1.0)
            val opened = { compose.runOnIdle { showBenchmarks.value = false } }
            val eligible = { expected: Boolean ->
                click("Tournament")
                click("Choose voices")
                click("RTF < 1")
                val row = compose.onNodeWithText("Speaker fast")
                if (expected) row.assertExists() else row.assertDoesNotExist()
                compose.runOnIdle { showBenchmarks.value = true }
            }
            opened()
            eligible(true)

            engine.failed = setOf("fast")
            click("Retest")
            waitFor { !vm.state.value.running && vm.state.value.rows.singleOrNull()?.ok == false }
            assertNull(graph.benchmarkHistory.currentMeasurement(key, graph.deviceName))
            assertEquals(passed, graph.benchmarkHistory.history(key, graph.deviceName).single())
            opened()
            eligible(false)

            engine.failed = emptySet()
            click("Retest failed models")
            waitFor { !vm.state.value.running && vm.state.value.rows.singleOrNull()?.ok == true }
            assertFalse(graph.benchmarkHistory.latestAttemptFailed(key, graph.deviceName))
            opened()
            eligible(true)
        } finally {
            store.clear()
        }
    }

    @Test
    fun ordinarySpeechUpdatesAnOpenVoicePickerWithoutAddingPerformanceEligibility() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val model = model("reading", "en").let {
            it.copy(voices = it.voices + Voice("untested", "Other speaker", "en"))
        }
        graph.catalog.add(model)
        val engine = BenchmarkEngine()
        graph.engineRegistry.register(engine)
        val compare = CompareViewModel(graph, "Tournament text")
        val store = ViewModelStore().apply { put("compare", compare) }
        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(compare) } }
            click("Tournament")
            click("Choose voices")
            click("Test status")
            click("Working")
            compose.onNodeWithText("Speaker reading").assertDoesNotExist()
            runBlocking {
                graph.engineManager.synthesize(
                    model, "reading", "Private text.", SynthesisParams.DEFAULT, operation = SynthesisOperation.READING,
                ).collect()
            }
            compose.onNodeWithText("Speaker reading").assertExists()
            compose.onNodeWithText("Other speaker").assertDoesNotExist()
            assertNull(graph.benchmarkHistory.currentMeasurement(ModelBenchmark.key(model), graph.deviceName))
            assertTrue(SynthesisHistory(PrefsPreferenceStore(graph.appContext)).evidence(model, "reading").working)
            click("RTF < 1")
            compose.onNodeWithText("Speaker reading").assertDoesNotExist()
            click("RTF < 1")
            click("Working")
            click("Latest attempt failed")
            compose.onNodeWithText("Speaker reading").assertDoesNotExist()
            engine.failed = setOf("reading")
            runBlocking {
                runCatching {
                    graph.engineManager.synthesize(
                        model, "reading", "Different text.", SynthesisParams.DEFAULT, operation = SynthesisOperation.READING,
                    ).collect()
                }
            }
            compose.onNodeWithText("Speaker reading").assertExists()
            compose.onNodeWithText("Worked before · Latest attempt failed", substring = true).assertExists()
            compose.onNodeWithText("Other speaker").assertDoesNotExist()
        } finally {
            store.clear()
        }
    }

    private fun model(id: String, locale: String): ModelDescriptor =
        testDescriptor(id, "fixture", voices = listOf(Voice(id, "Speaker $id", locale)))
            .copy(displayName = "Shared name", source = ModelSource("account/shared", "revision-demo", id))

    private fun click(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitFor(done: () -> Boolean) {
        compose.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idle()
            done()
        }
    }

    private class BenchmarkEngine : VoiceEngine by FakeEngine("fixture") {
        data class Call(val model: String, val text: String, val languageSetting: Float)

        val calls = CopyOnWriteArrayList<Call>()
        @Volatile var failed = emptySet<String>()
        @Volatile var blocked: Pair<String, CompletableDeferred<Unit>>? = null

        override fun synthesize(text: String, voiceId: String, params: SynthesisParams) = flow {
            calls += Call(voiceId, text, params.value("language", -1f))
            blocked?.takeIf { it.first == voiceId }?.let { (_, gate) -> withContext(NonCancellable) { gate.await() } }
            if (voiceId in failed) emit(floatArrayOf(Float.NaN)) else emit(FloatArray(22_050 * 4) { 0.25f })
        }
    }
}
