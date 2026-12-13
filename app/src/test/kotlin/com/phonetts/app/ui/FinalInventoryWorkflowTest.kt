package com.phonetts.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import com.phonetts.app.Screen
import com.phonetts.app.manage.ModelBackupProgress
import com.phonetts.app.manage.ModelManagementScreen
import com.phonetts.app.manage.ModelManagementViewModel
import com.phonetts.app.stats.StatsScreen
import com.phonetts.app.stats.StatsViewModel
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.engine.Voice
import com.phonetts.core.metrics.BenchmarkHistory
import com.phonetts.core.metrics.UsageStatsSnapshot
import com.phonetts.core.metrics.UsageStatsStore
import com.phonetts.core.model.ModelProblem
import com.phonetts.core.prefs.InMemoryPreferenceStore
import com.phonetts.core.prefs.ResourceUsageStore
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.registry.ModelManager
import com.phonetts.core.storage.ModelArchive
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.FavoritesStore
import com.phonetts.core.store.InMemoryDurableStore
import com.phonetts.core.testing.testDescriptor
import com.phonetts.core.download.hf.DownloadDiagnosticsLog
import com.phonetts.core.download.builtin.BuiltInCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "en-rUS-w480dp-h900dp-mdpi")
class FinalInventoryWorkflowTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test
    fun localizedListeningCountsAndSavedInventoryShortcuts() {
        val store = InMemoryDurableStore()
        val prefs = InMemoryPreferenceStore()
        val catalog = ModelCatalog().apply {
            add(testDescriptor("local", "test-engine").copy(displayName = "Installed name", voices = listOf(Voice("default", "Favorite speaker", "en")), defaultVoiceId = "default"))
        }
        val usage = UsageStatsStore(store).apply { restoreSnapshot(UsageStatsSnapshot(10_000, 535_119, 10_000, emptyMap())) }
        val favorites = FavoritesStore(store).apply {
            setFavoriteVoice("local", "default", true)
            setFavoriteModel("different-model", true)
            flagModel("flagged-model", "Model note")
        }
        val vm = StatsViewModel(
            usage, ModelManager(catalog, { 4096 }, { false }), ResourceUsageStore(prefs),
            BenchmarkHistory(prefs), favorites, DownloadDiagnosticsLog(DurableErrorLog(store)), "test-device",
        )
        val lifecycle = ViewModelStore().apply { put("stats", vm) }
        try {
            compose.setContent { PhoneTtsTheme { StatsScreen(vm) } }
            awaitText("535,119")
            compose.onNodeWithText("10,000").assertIsDisplayed()
            click("Favorite voices (1)")
            compose.onNodeWithText("Favorite speaker").assertIsDisplayed()
            compose.onNodeWithText("different-model").assertDoesNotExist()
            click("Close")
            click("Favorite models (1)")
            compose.onNodeWithText("different-model").assertIsDisplayed()
            compose.onNodeWithText("Favorite speaker").assertDoesNotExist()
            click("Close")
            click("Flagged models (1)")
            compose.onNodeWithText("Model note", substring = true).assertIsDisplayed()
            click("Clear flag")
            awaitText("No entries yet.")
            assertTrue(favorites.flaggedModels().isEmpty())
        } finally {
            lifecycle.clear()
        }
    }

    @Test
    @Config(qualifiers = "de-rDE-w360dp-h800dp-mdpi")
    fun germanNumbersRenderUnderNarrowWidth() {
        val snapshot = UsageStatsSnapshot(10_000, 535_119, 10_000, emptyMap())
        compose.setContent {
            PhoneTtsTheme {
                com.phonetts.app.stats.StatsContent(StatsViewModel.UiState(usage = snapshot)) { _, _ -> }
            }
        }
        compose.onNodeWithText("535.119").assertIsDisplayed()
        compose.onNodeWithText("10.000").assertIsDisplayed()
    }

    @Test
    fun storageScopeNumericFiltersAndTroubleshootingUseActualDownloadedControls() {
        val catalog = ModelCatalog().apply {
            add(testDescriptor("local", "test-engine").copy(displayName = "Managed fixture"))
            add(testDescriptor("system", "system_tts").copy(displayName = "Provider fixture", systemManaged = true))
            markUnresolved("incomplete", "Missing test companion", ModelProblem.MISSING_COMPANIONS)
        }
        val scans = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val manager = ModelManager(catalog, { id -> scans.add(id); 2L * 1024 * 1024 }, { false })
        val vm = ModelManagementViewModel(manager, ResourceUsageStore(InMemoryPreferenceStore()), { 0L })
        val lifecycle = ViewModelStore().apply { put("models", vm) }
        try {
            compose.setContent { PhoneTtsTheme { ModelManagementScreen(vm) } }
            awaitText("4.0 MB managed model files")
            assertTrue("Android providers should never be sized", "system" !in scans)
            val list = compose.onNode(hasScrollAction())
            list.performScrollToIndex(4)
            awaitText("Android TTS providers")
            compose.onNodeWithText("Android-managed storage", substring = true).assertExists()
            list.performScrollToIndex(2)
            click("Details")
            compose.onNodeWithText("Add the companion files from the same revision and variant.").assertExists()
            click("Model file requirements")
            compose.onNodeWithText("Copy Piper file requirements").assertExists()
            click("Close")
            click("Hide details")
            list.performScrollToIndex(1)
            click("Filters")
            compose.onNodeWithText("Min size (MB)").performTextReplacement("3")
            compose.onNodeWithText("Max size (MB)").performTextReplacement("1")
            compose.onNodeWithText("Apply size filter").assertIsNotEnabled()
            compose.onNodeWithText("Minimum must be at most maximum.").assertExists()
            compose.onNodeWithText("Max size (MB)").performTextReplacement("")
            click("Apply size filter")
            assertEquals(3L * 1024 * 1024, compose.runOnIdle { vm.state.value.minSizeBytes })
            click("Done")
            click("Filters (1)")
            click("Clear filters")
            assertEquals(null, compose.runOnIdle { vm.state.value.minSizeBytes })
        } finally {
            lifecycle.clear()
        }
    }

    @Test
    fun helpSearchRendersAndCopiesVerifiedAlternateLayout() {
        lateinit var clipboard: ClipboardManager
        compose.setContent {
            clipboard = LocalClipboardManager.current
            PhoneTtsTheme { HelpScreen() }
        }
        compose.onNodeWithText("Search Help").performTextReplacement("KittenTTS")
        compose.onNodeWithText("voices/<name>.bin", substring = true).assertExists()
        click("Copy KittenTTS file requirements")
        val copied = compose.runOnIdle { clipboard.getText()?.text.orEmpty() }
        assertTrue(copied.contains("voices.npz"))
        assertTrue(copied.contains("voices/<name>.bin"))
        assertTrue(copied.contains("ONNX2"))
        val catalogModel = BuiltInCatalog.KITTEN_NANO
        click("Copy ${catalogModel.displayName} download list")
        val downloadList = compose.runOnIdle { clipboard.getText()?.text.orEmpty() }
        assertTrue(downloadList.contains("${catalogModel.repoId} @ ${catalogModel.revision}"))
        assertTrue(catalogModel.files.all { it.localName in downloadList })
    }

    @Test
    @Config(qualifiers = "en-rUS-w480dp-h320dp-land-mdpi", fontScale = 1.7f)
    fun boundedOptionsRemainSearchableAtLargeFontSize() {
        val choices = (1..150).map { "Engine $it" }
        val open = mutableStateOf(false)
        var selected = ""
        compose.setContent {
            PhoneTtsTheme {
                TextButton(onClick = { open.value = true }) { Text("Show options") }
                if (open.value) SearchableOptions(
                    "Choose engine", choices, "Engine 150", { it }, onDismiss = { open.value = false },
                    onSelect = { selected = it },
                )
            }
        }
        click("Show options")
        compose.onNodeWithText("Search options").performTextReplacement("150")
        compose.onNodeWithText("Engine 150").assertIsSelected().assertIsDisplayed()
        click("Engine 150")
        assertEquals("Engine 150", selected)
    }

    @Test
    fun backupControlsShowMeasuredAndUnknownTotalsAndCancel() {
        var cancelled = false
        val operation = androidx.compose.runtime.mutableStateOf(
            ModelManagementViewModel.BackupOperation(false, progress = ModelArchive.Progress(1, 4, 1024, 4096, "model.onnx")),
        )
        compose.setContent { PhoneTtsTheme { Column { ModelBackupProgress(operation.value) { cancelled = true } } } }
        compose.onNodeWithText("1 / 4 files", substring = true).assertExists()
        compose.onNodeWithText("model.onnx").assertExists()
        click("Cancel transfer")
        assertTrue(cancelled)
        compose.runOnIdle { operation.value = operation.value.copy(restore = true, progress = ModelArchive.Progress(1, bytesTransferred = 1024)) }
        compose.onNodeWithText("1 files", substring = true).assertExists()
        compose.onNodeWithText("1 / 4 files", substring = true).assertDoesNotExist()
    }

    @Test
    fun drawerOffersSecondaryDestinationsAndReturnsRequestedRoute() {
        var selected: Screen? = null
        compose.setContent {
            PhoneTtsTheme {
                com.phonetts.app.ui.nav.AppDrawer(rememberDrawerState(DrawerValue.Open), Screen.MAIN, null, { selected = it }) {
                    com.phonetts.app.ui.nav.ScreenHeader("Home")
                }
            }
        }
        compose.onNodeWithText("Benchmarks").assertIsDisplayed()
        compose.onNodeWithText("Help").assertIsDisplayed()
        compose.onNodeWithText("Library").assertDoesNotExist()
        click("Stats")
        assertEquals(Screen.STATS, selected)
    }

    private fun click(label: String) = compose.onNode(hasText(label)).performSemanticsAction(SemanticsActions.OnClick)

    private fun awaitText(label: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
