package com.phonetts.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.compare.CompareScreen
import com.phonetts.app.compare.CompareViewModel
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.engine.Voice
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
@Config(sdk = [34], qualifiers = "w480dp-h920dp-mdpi")
class ComparisonCompletionTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test
    fun workloadUpdatesAndBothClipsSeekAndSwapWithoutRegeneration() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val first = testDescriptor("compare-first", "fixture", voices = listOf(Voice("first", "First voice", "en")))
        val other = testDescriptor("compare-other", "fixture", voices = listOf(Voice("other", "Other voice", "en")))
        graph.catalog.add(first)
        graph.catalog.add(other)
        val engine = FakeEngine("fixture", audio = listOf(FloatArray(44_100) { 0.2f }, FloatArray(22_050) { 0.12f }))
        graph.engineRegistry.register(engine)
        val vm = CompareViewModel(graph, "First sample. Second sample.")
        val store = ViewModelStore().apply { put("compare", vm) }
        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(vm) } }
            compose.onNodeWithText("Generation estimate unavailable").assertExists()
            compose.runOnIdle {
                graph.benchmarkHistory.record(BenchmarkRecord(ModelBenchmark.key(first), graph.deviceName, 1, 0.5))
                graph.benchmarkHistory.record(BenchmarkRecord(ModelBenchmark.key(other), graph.deviceName, 1, 1.2))
            }
            compose.onNodeWithText("Generation · ~", substring = true).assertExists()
            click("Generate & compare")
            waitFor { !vm.state.value.busy && vm.state.value.resultA != null && vm.state.value.resultB != null }
            compose.onNodeWithText("Generation · clips ready").assertExists()
            compose.onNodeWithContentDescription("Seek clip A").performSemanticsAction(SemanticsActions.SetProgress) { it(1.25f) }
            compose.onNodeWithContentDescription("Seek clip B").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
            compose.runOnIdle {
                assertEquals(1.25, vm.state.value.clipPositions[CompareViewModel.Slot.A] ?: -1.0, 0.01)
                assertEquals(2.0, vm.state.value.clipPositions[CompareViewModel.Slot.B] ?: -1.0, 0.01)
            }
            click("Swap A and B")
            compose.runOnIdle {
                assertEquals(other.modelId, vm.state.value.a.descriptor?.modelId)
                assertEquals(2.0, vm.state.value.clipPositions[CompareViewModel.Slot.A] ?: -1.0, 0.01)
                assertEquals(1.25, vm.state.value.clipPositions[CompareViewModel.Slot.B] ?: -1.0, 0.01)
            }
            click("Play A")
            click("Restart B")
            assertEquals(2, engine.synthesizeCount)
        } finally {
            store.clear()
        }
    }

    @Test
    fun mixPickerPreservesSearchAndAuditionDoesNotChooseASpeaker() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val mix = testDescriptor("mix-model", "fixture", voices = listOf(
            Voice("first", "First voice", "en"),
            Voice("second", "Second voice", "en"),
        )).copy(supportsVoiceBlend = true)
        graph.catalog.add(mix)
        graph.catalog.add(testDescriptor("discrete", "fixture"))
        val engine = FakeEngine("fixture", audio = listOf(FloatArray(22_050) { 0.2f }))
        graph.engineRegistry.register(engine)
        val vm = MixVoicesViewModel(graph, mix)
        val store = ViewModelStore().apply { put("mix", vm) }
        try {
            compose.setContent { PhoneTtsTheme { MixVoicesScreen(vm) } }
            click(mix.displayName)
            compose.onNodeWithText("Model discrete").assertDoesNotExist()
            compose.onNodeWithContentDescription("Close voice picker").performSemanticsAction(SemanticsActions.OnClick)
            click("Voice A · First voice")
            compose.onNodeWithText("Search voices").performTextInput("Second")
            compose.onNodeWithContentDescription("Preview Second voice").performSemanticsAction(SemanticsActions.OnClick)
            waitFor { engine.synthesizeCount > 0 }
            assertEquals("first", vm.state.value.voiceAId)
            compose.onNodeWithContentDescription("Close voice picker").performSemanticsAction(SemanticsActions.OnClick)
            click("Voice A · First voice")
            compose.onNodeWithText("Second", substring = false).assertExists()
            compose.onNodeWithText("First voice").assertDoesNotExist()
            click("Second voice")
            assertEquals("second", vm.state.value.voiceAId)
        } finally {
            store.clear()
        }
    }

    @Test
    fun mixedLanguageRosterCanStartAfterConfirmationAndHidesFlags() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val english = testDescriptor("english-model", "fixture", voices = listOf(Voice("en", "English voice", "en")))
        val arabic = testDescriptor("arabic-model", "fixture", voices = listOf(Voice("ar", "Arabic voice", "ar")))
        graph.catalog.add(english)
        graph.catalog.add(arabic)
        graph.favoritesStore.flagModel(arabic.modelId, "Prior flag", 1)
        graph.engineRegistry.register(FakeEngine("fixture", audio = listOf(FloatArray(22_050) { 0.2f })))
        val vm = CompareViewModel(graph, "Comparison sentence.")
        val store = ViewModelStore().apply { put("compare", vm) }
        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(vm) } }
            click("Tournament")
            click("Sample language · Unspecified")
            click("en")
            click("Choose voices")
            click("Select matching voices")
            click("Done (2 selected)")
            click("Start blind tournament (2 entries)")
            compose.onNodeWithText("Sample language differs").assertExists()
            click("Start anyway")
            waitFor { vm.state.value.tournament.canPick }
            compose.onNodeWithText("Undo entry flag").assertDoesNotExist()
            compose.onNodeWithText("Original estimate", substring = true).assertDoesNotExist()
            compose.onNodeWithText("English voice", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Arabic voice", substring = true).assertDoesNotExist()
            assertTrue(vm.state.value.tournament.canPick)
        } finally {
            store.clear()
        }
    }

    private fun click(label: String) = compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)

    private fun waitFor(done: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }
}
