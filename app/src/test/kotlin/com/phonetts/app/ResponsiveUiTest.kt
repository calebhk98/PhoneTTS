package com.phonetts.app

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.compare.CompareScreen
import com.phonetts.app.compare.CompareViewModel
import com.phonetts.app.ui.TtsScreen
import com.phonetts.app.ui.TtsViewModel
import com.phonetts.app.ui.nav.AppDrawer
import com.phonetts.app.ui.nav.SimpleScaffold
import com.phonetts.app.ui.nav.VoicesTab
import com.phonetts.app.ui.nav.VoicesTabs
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.testing.testDescriptor
import com.phonetts.app.testing.createRobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class ResponsiveUiTest {
    @get:Rule
    val compose = createRobolectricComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph

    @Test
    fun downloadedTabFitsItsLabelAtLargeFontScale() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                PhoneTtsTheme {
                    Box(Modifier.width(320.dp)) {
                        var tab by remember { mutableStateOf(VoicesTab.DOWNLOADED) }
                        VoicesTabs(tab) { tab = it }
                    }
                }
            }
        }
        compose.onNodeWithText("Downloaded", useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                action(layouts)
                val layout = layouts.single()
                assertEquals(1, layout.lineCount)
                assertFalse(
                    "Downloaded exceeded its tab: size=${layout.size}, width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight}",
                    layout.hasVisualOverflow,
                )
            }
    }

    @Test
    fun largeComparisonSampleKeepsGenerationVisibleAndPreservesTheWholeText() {
        val text = "A long document to compare. ".repeat(2_000)
        val store = ViewModelStore()
        val vm = CompareViewModel(graph, text)
        store.put("compare", vm)
        try {
            compose.setContent { PhoneTtsTheme { CompareScreen(vm) } }
            compose.onNodeWithText("Generate & compare").assertIsDisplayed()
            compose.onNodeWithText("Sample text").performClick()
            compose.onNodeWithText("Done").assertIsDisplayed().performClick()
            assertEquals(text, vm.state.value.text)
        } finally {
            store.clear()
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-mdpi")
    fun shortLandscapeStillShowsDocumentAndPlayback() {
        val model = testDescriptor("landscape", "fixture")
        graph.catalog.add(model)
        val store = ViewModelStore()
        val vm = TtsViewModel(graph)
        store.put("reader", vm)
        vm.setText("A landscape document. Another sentence.")
        try {
            compose.setContent {
                PhoneTtsTheme {
                    AppDrawer(rememberDrawerState(DrawerValue.Closed), Screen.MAIN, null, {}) { TtsScreen(vm, {}) }
                }
            }
            compose.onNodeWithText("A landscape document. Another sentence.").assertIsDisplayed()
            compose.onNodeWithContentDescription("Play").assertIsDisplayed()
            compose.onNodeWithContentDescription("Open navigation menu").assertIsDisplayed()
        } finally {
            store.clear()
        }
    }

    @Test
    fun hamburgerMenuStillOpensAndRoutesToBenchmarks() {
        var selected by mutableStateOf(Screen.LIBRARY)
        compose.setContent {
            PhoneTtsTheme {
                AppDrawer(rememberDrawerState(DrawerValue.Closed), selected, null, { selected = it }) {
                    SimpleScaffold(title = selected.name, onBack = {}) {}
                }
            }
        }
        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Benchmarks").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(Screen.BENCHMARK, selected) }
        compose.onNodeWithContentDescription("Open navigation menu").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }
}
