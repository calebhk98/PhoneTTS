package com.phonetts.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.PrefsPreferenceStore
import com.phonetts.app.compare.CompareScreen
import com.phonetts.app.compare.CompareViewModel
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.engine.Voice
import com.phonetts.core.metrics.BenchmarkHistory
import com.phonetts.core.metrics.BenchmarkRecord
import com.phonetts.core.metrics.ModelBenchmark
import com.phonetts.core.testing.FakeEngine
import com.phonetts.core.testing.testDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class TournamentWorkflowTest {
    @get:Rule
    val compose = createRobolectricComposeRule()

    @Test
    fun benchmarkUpdatesAnOpenPickerAndTheCommittedRosterStartsWithAnUntestedVoice() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val fast = testDescriptor("fast", "fixture", voices = listOf(Voice("a", "Anna", "en")))
            .copy(assetPaths = mapOf("model" to "/fast/model.onnx"))
        val untested = testDescriptor("untested", "fixture", voices = listOf(Voice("b", "Bea", "en")))
            .copy(assetPaths = mapOf("model" to "/untested/model.onnx"))
        graph.catalog.add(fast)
        graph.catalog.add(untested)
        val engine = FakeEngine("fixture", audio = listOf(FloatArray(22_050) { 0.2f }))
        graph.engineRegistry.register(engine)
        graph.benchmarkHistory.record(BenchmarkRecord("fixture", graph.deviceName, 1L, 0.18))
        val store = ViewModelStore()
        val vm = CompareViewModel(graph, "A test sentence.")
        store.put("compare", vm)

        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(vm) } }
            compose.onNodeWithText("Tournament").performClick()
            compose.onNodeWithText("Start blind tournament (0 entries)").assertIsNotEnabled()
            compose.onNodeWithText("Choose voices").performClick()
            compose.onNodeWithText("RTF < 1").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Older benchmarks need rerunning").assertExists()
            compose.onNodeWithText("Anna").assertDoesNotExist()

            val key = ModelBenchmark.key(fast)
            compose.runOnIdle {
                graph.benchmarkHistory.record(BenchmarkRecord(key, graph.deviceName, 2L, 0.25))
            }
            compose.onNodeWithText("Anna").assertExists()
            compose.onNodeWithText("Bea").assertDoesNotExist()
            val preferences = PrefsPreferenceStore(graph.appContext)
            assertEquals(0.25, BenchmarkHistory(preferences).currentMeasurement(key, graph.deviceName)?.realTimeFactor)
            for (rtf in listOf(1.0, 1.01)) {
                compose.runOnIdle {
                    graph.benchmarkHistory.replaceHistory(key, graph.deviceName, listOf(BenchmarkRecord(key, graph.deviceName, 2L, rtf)))
                }
                compose.onNodeWithText("No measured models below RTF 1").assertExists()
                compose.onNodeWithText("Anna").assertDoesNotExist()
            }
            compose.runOnIdle { graph.benchmarkHistory.recordFailure(key, graph.deviceName, 3L) }
            compose.onNodeWithText("Latest benchmarks failed").assertExists()
            compose.runOnIdle { graph.benchmarkHistory.record(BenchmarkRecord(key, graph.deviceName, 4L, 0.99)) }

            compose.onNodeWithText("Anna").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Done (1 selected)").assertExists()
            compose.onNodeWithText("Select matching voices").assertIsNotEnabled()
            compose.onNodeWithText("RTF < 1").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Search voices").performClick().performTextInput("Be")
            compose.onNodeWithText("Anna").assertDoesNotExist()
            compose.onNodeWithText("Bea").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Done (2 selected)").performSemanticsAction(SemanticsActions.OnClick)

            compose.onNodeWithText("Bracket roster (2)").assertExists()
            compose.onNodeWithText("Model fast - Anna").assertExists()
            compose.onNodeWithText("Model untested - Bea").assertExists()
            compose.onNodeWithText("1 round · Up to 1 comparison").assertExists()
            compose.onNodeWithText("Choose voices").performClick()
            compose.onNodeWithText("Done (2 selected)").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Start blind tournament (2 entries)").assertIsEnabled().performClick()
            compose.runOnIdle {
                assertTrue(vm.state.value.tournament.running)
                assertEquals(setOf("a", "b"), vm.state.value.tournament.roster.map { it.voiceId }.toSet())
            }
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                vm.state.value.tournament.let { it.canPick || it.complete }
            }
            assertTrue("Tournament state: ${vm.state.value.tournament}; errors: ${graph.durableErrorLog.entries()}", vm.state.value.tournament.canPick)
            compose.onNodeWithText("Round 1 of 1 · Match 1 of 1").assertExists()
        } finally {
            store.clear()
        }
    }

    @Test
    fun favoriteAndBulkPicksKeepDistinctSpeakersAndVariantsAcrossFilters() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val first = testDescriptor("variant-1", "fixture", voices = listOf(
            Voice("voice-1", "First speaker", "en"),
            Voice("voice-2", "Second speaker", "en"),
        )).copy(displayName = "Shared model name")
        val second = testDescriptor("variant-2", "fixture", voices = listOf(
            Voice("voice-1", "Third speaker", "en"),
        )).copy(displayName = "Shared model name")
        graph.catalog.add(first)
        graph.catalog.add(second)
        graph.favoritesStore.setFavoriteVoice(first.modelId, "voice-2", favorite = true)
        val store = ViewModelStore()
        val vm = CompareViewModel(graph, "A test sentence.")
        store.put("compare", vm)

        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(vm) } }
            compose.onNodeWithText("Tournament").performClick()
            compose.onNodeWithText("Choose voices").performClick()
            compose.onNodeWithText("Favorites").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Select matching voices").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Done (1 selected)").assertExists()
            compose.onNodeWithText("Favorites").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Select matching voices").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Done (3 selected)").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Start blind tournament (3 entries)").assertIsEnabled()
            compose.runOnIdle {
                assertEquals(
                    setOf("variant-1" to "voice-1", "variant-1" to "voice-2", "variant-2" to "voice-1"),
                    vm.state.value.tournament.roster.map { it.descriptor.modelId to it.voiceId }.toSet(),
                )
            }

            compose.onNodeWithText("Choose voices").performClick()
            compose.onNodeWithText("Favorites").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Second speaker").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithContentDescription("Close voice picker").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Bracket roster (2)").assertExists()
            compose.onNodeWithText("Start blind tournament (2 entries)").assertIsEnabled()
        } finally {
            store.clear()
        }
    }

}
