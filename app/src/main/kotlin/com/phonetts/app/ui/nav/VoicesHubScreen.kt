package com.phonetts.app.ui.nav

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.phonetts.app.AppGraph
import com.phonetts.app.compare.CompareScreen
import com.phonetts.app.compare.CompareViewModel
import com.phonetts.app.device.DeviceInfo
import com.phonetts.app.hf.DownloadNotifier
import com.phonetts.app.hf.HfBrowseScreen
import com.phonetts.app.hf.HfBrowseViewModel
import com.phonetts.app.manage.ModelManagementScreen
import com.phonetts.app.manage.ModelManagementViewModel
import com.phonetts.app.ui.MixVoicesScreen
import com.phonetts.app.ui.MixVoicesViewModel
import com.phonetts.app.ui.TtsViewModel
import com.phonetts.app.ui.theme.PhoneTtsLayout

/**
 * The Voices hub (bottom-nav destination #3): one place to answer "which voice do I use?", instead
 * of Browse/Downloaded/Mix/Compare each being a separate top-level drawer destination. A
 * [VoicesTabs] switches between the four - each tab keeps exactly the ViewModel wiring (and
 * the "leaving this tab" side effects: `refreshModels()`/`stop()`) that MainActivity's old
 * per-[com.phonetts.app.Screen] drawer branches used to run on navigate-away, now run from a
 * [DisposableEffect] when a tab's content leaves composition (switching tabs, or leaving the hub
 * for another bottom destination, both dispose it the same way).
 */
@Composable
fun VoicesHubScreen(
    graph: AppGraph,
    ttsViewModel: TtsViewModel,
    selectedTab: VoicesTab,
    onSelectTab: (VoicesTab) -> Unit,
    onOpenBenchmarks: (() -> Unit)? = null,
) {
    val tabState = rememberSaveableStateHolder()
    SimpleScaffold(title = "Voices") {
        Column(Modifier.fillMaxSize()) {
            VoicesTabs(selectedTab, onSelectTab)
            Box(Modifier.weight(1f)) {
                tabState.SaveableStateProvider(selectedTab.name) {
                    when (selectedTab) {
                        VoicesTab.BROWSE -> BrowseTabContent(graph, ttsViewModel) { onSelectTab(VoicesTab.DOWNLOADED) }
                        VoicesTab.DOWNLOADED -> DownloadedTabContent(graph, ttsViewModel, onSelectTab, onOpenBenchmarks)
                        VoicesTab.MIX -> MixTabContent(graph, ttsViewModel)
                        VoicesTab.COMPARE -> CompareTabContent(graph, ttsViewModel, onOpenBenchmarks)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VoicesTabs(selectedTab: VoicesTab, onSelectTab: (VoicesTab) -> Unit) {
    val scroll = rememberScrollState()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val labels = VoicesTab.entries.map { tab -> measurer.measure(tab.label, style = style, softWrap = false).size }
    val height = with(density) {
        (labels.maxOf { it.height }.toDp() + PhoneTtsLayout.gap).coerceAtLeast(PhoneTtsLayout.touchTarget)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val minWidth = (maxWidth / VoicesTab.entries.size).coerceIn(72.dp, 144.dp)
                Row(Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup()) {
                    VoicesTab.entries.forEachIndexed { index, tab ->
                        val selected = tab == selectedTab
                        val requester = remember { BringIntoViewRequester() }
                        LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
                        val width = with(density) {
                            (labels[index].width.toDp() + PhoneTtsLayout.margin + 1.dp).coerceAtLeast(minWidth)
                        }
                        Box(
                            modifier = Modifier.width(width).height(height).bringIntoViewRequester(requester)
                                .selectable(selected, role = Role.Tab, onClick = { onSelectTab(tab) }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                tab.label,
                                Modifier.fillMaxWidth().padding(horizontal = PhoneTtsLayout.gap),
                                style = style,
                                textAlign = TextAlign.Center,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (selected) {
                                Box(
                                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

/** Same [HfBrowseViewModel] wiring MainActivity's old Screen.BROWSE branch built, including the
 * auto-resume-on-connectivity hookup (issue #105); `refreshModels()` on leaving so a download picked
 * up here shows up in the model dropdown and Downloaded tab right away (unchanged from before). */
@Composable
private fun BrowseTabContent(graph: AppGraph, ttsViewModel: TtsViewModel, onOpenDownloads: () -> Unit) {
    val hfViewModel: HfBrowseViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                HfBrowseViewModel(
                    graph.hfCatalog,
                    graph.hfDownloader,
                    graph.catalog,
                    isRuntimeAvailable = { id -> graph.runtimeRegistry.get(id)?.isAvailable() == true },
                    notifier = DownloadNotifier(graph.appContext),
                    benchmarkHistory = graph.benchmarkHistory,
                    knownEngineIds = graph.engineRegistry.list().map { it.id },
                    totalRamBytes = { DeviceInfo.totalRamBytes(graph.appContext) },
                )
            }
        },
    )
    DisposableEffect(hfViewModel) {
        val connectivity = graph.appContext.getSystemService(ConnectivityManager::class.java)
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = hfViewModel.onConnectivityAvailable()
            }
        connectivity?.registerDefaultNetworkCallback(callback)
        onDispose {
            connectivity?.unregisterNetworkCallback(callback)
            ttsViewModel.refreshModels()
        }
    }
    HfBrowseScreen(hfViewModel, onOpenDownloads = onOpenDownloads)
}

/** Same [ModelManagementViewModel] wiring MainActivity's old Screen.MANAGE branch built. The
 * "Add model" menu's "Browse Hugging Face" choice just switches this hub to the Browse tab; "Import
 * from folder" still routes through [TtsViewModel.sideloadFolder] like the old drawer action did. */
@Composable
private fun DownloadedTabContent(
    graph: AppGraph,
    ttsViewModel: TtsViewModel,
    onSelectTab: (VoicesTab) -> Unit,
    onOpenBenchmarks: (() -> Unit)?,
) {
    val manageViewModel: ModelManagementViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                ModelManagementViewModel(
                    modelManager = graph.modelManager,
                    resourceUsage = graph.resourceUsageStore,
                    availableRamBytes = graph::availableRamBytes,
                    totalRamBytes = { DeviceInfo.totalRamBytes(graph.appContext) },
                    benchmarkHistory = graph.benchmarkHistory,
                    deviceName = graph.deviceName,
                    catalogRevision = graph.catalog.revision,
                    synthesisHistory = graph.synthesisHistory,
                    sessionState = graph.sessionState,
                    transferModelBackup = { uri, restore, control, progress ->
                        if (restore) graph.modelBackup.restore(uri, control, progress) else graph.modelBackup.export(uri, control, progress)
                    },
                )
            }
        },
    )
    DisposableEffect(manageViewModel) { onDispose { ttsViewModel.refreshModels() } }
    val ttsState by ttsViewModel.state.collectAsState()
    ModelManagementScreen(
        viewModel = manageViewModel,
        onBrowseHuggingFace = { onSelectTab(VoicesTab.BROWSE) },
        onImportFolder = ttsViewModel::sideloadFolder,
        onImportFiles = ttsViewModel::sideloadFiles,
        onOpenBenchmarks = onOpenBenchmarks,
        importStatus = ttsState.modelImportStatus,
        importing = ttsState.importingModel,
    )
}

/** Same [MixVoicesViewModel] wiring MainActivity's old Screen.MIX branch built - keyed off the
 * whole catalog rather than the main screen's current selection (issue #11), so it works even
 * before anything is selected on Home. */
@Composable
private fun MixTabContent(graph: AppGraph, ttsViewModel: TtsViewModel) {
    val ttsState by ttsViewModel.state.collectAsState()
    val mixViewModel: MixVoicesViewModel =
        viewModel(factory = viewModelFactory { initializer { MixVoicesViewModel(graph, ttsState.selected) } })
    DisposableEffect(mixViewModel) { onDispose { ttsViewModel.refreshModels() } }
    MixVoicesScreen(mixViewModel)
}

/** Same [CompareViewModel] wiring MainActivity's old Screen.COMPARE branch built; stops playback on
 * leaving the tab exactly like the old drawer's onNavigate used to. */
@Composable
private fun CompareTabContent(graph: AppGraph, ttsViewModel: TtsViewModel, onOpenBenchmarks: (() -> Unit)?) {
    val ttsState by ttsViewModel.state.collectAsState()
    val compareViewModel: CompareViewModel =
        viewModel(factory = viewModelFactory { initializer { CompareViewModel(graph, ttsState.text) } })
    DisposableEffect(compareViewModel) {
        compareViewModel.setPlaybackVisible(true)
        onDispose { compareViewModel.setPlaybackVisible(false) }
    }
    CompareScreen(compareViewModel, onUseVoice = ttsViewModel::selectFavoriteVoice, onOpenBenchmarks = onOpenBenchmarks)
}
