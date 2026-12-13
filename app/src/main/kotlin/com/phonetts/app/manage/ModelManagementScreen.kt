package com.phonetts.app.manage

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.phonetts.app.ui.InventorySearch
import com.phonetts.app.ui.InventorySheet
import com.phonetts.app.ui.ModelFileReferenceAction
import com.phonetts.app.ui.troubleshooting
import com.phonetts.app.ui.SearchableOptions
import com.phonetts.app.ui.numericBoundText
import com.phonetts.app.ui.parseNumericBounds
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.pickers.ModelPerformance
import com.phonetts.app.ui.pickers.VoiceTestFilter
import com.phonetts.app.ui.theme.Panel
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.OptionsSheet
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.download.hf.HfEndpoints
import com.phonetts.core.format.ByteFormat
import com.phonetts.core.format.CountFormat
import com.phonetts.core.metrics.SynthesisObservation
import java.text.DateFormat
import java.util.Date
import com.phonetts.core.model.DeviceRamFit
import com.phonetts.core.model.ExportableModel
import com.phonetts.core.model.ManageModelFacts
import com.phonetts.core.model.ModelListExport
import com.phonetts.core.model.Origin
import com.phonetts.core.registry.ManagedEngineFilter
import com.phonetts.core.registry.ManagedModelEntry
import com.phonetts.core.registry.ModelUsage
import com.phonetts.core.registry.UnresolvedModelUsage
import com.phonetts.core.resolver.SelectableEngine

/**
 * Lists every model currently in the catalog with its on-disk footprint and a Delete button
 * (spec §1.1.6, "removable models" finished with a UI). Deletion is fully derived from the
 * catalog too: no model is named here, so a newly registered model just shows up on next
 * [ModelManagementViewModel.refresh] with no code change (same SSOT discipline as the model
 * dropdown).
 *
 * Re-reads the catalog every time this screen is (re)entered, not just once at first creation
 * (issue #10 - the [ModelManagementViewModel] instance otherwise lives for the whole Activity and
 * would keep showing whatever was downloaded the FIRST time this screen was ever opened).
 *
 * Also lists downloaded-but-unidentified bundles (issue #8) and a storage-location picker so
 * models can be kept somewhere that survives an uninstall (issue #4/#5).
 *
 * "Add model" (issue: "Import model from folder" in the global drawer was bad UI - it's an action,
 * not a destination) lives here as an `ExtendedFloatingActionButton`: this is the one screen where
 * wanting to add a model is the obvious next step. [onBrowseHuggingFace] and [onImportFolder] are
 * callbacks rather than this screen owning navigation/a picker itself - [onImportFolder] is only
 * handed the picked [Uri], the caller decides what "import" means (sideloading into the catalog).
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun ModelManagementScreen(
    viewModel: ModelManagementViewModel,
    onBrowseHuggingFace: () -> Unit = {},
    onImportFolder: (Uri) -> Unit = {},
    onImportFiles: (List<Uri>) -> Unit = {},
    onOpenBenchmarks: (() -> Unit)? = null,
    importStatus: String? = null,
    importing: Boolean = false,
) {
    val state by viewModel.state.collectAsState()

    // Fixes issue #10: this composable re-enters every time the user navigates to this screen (the
    // caller un-mounts it on the way out), so LaunchedEffect(Unit) re-fires here even though the
    // ViewModel itself is a single long-lived instance whose init{} only ran once.
    LaunchedEffect(Unit) { viewModel.refresh() }

    val clipboard = LocalClipboardManager.current
    var statusFilter by rememberSaveable { mutableStateOf(InventoryFilter.ALL) }
    var storageExpanded by rememberSaveable { mutableStateOf(false) }
    var showStorageError by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmBulk by rememberSaveable { mutableStateOf(false) }
    val canChangeFiles = !state.storageBusy && !importing
    val hasLocalModels = state.usage.any { !it.descriptor.systemManaged } || state.unresolved.isNotEmpty()
    val hasModels = state.usage.isNotEmpty() || hasLocalModels
    val visibleEntries = remember(state.usage, state.unresolved, state.sort, state.query,
        state.originFilter, state.engineFilter, state.minSizeBytes, state.maxSizeBytes, statusFilter, state.benchmarkStatusByModelId) {
        ModelManagementViewModel.visibleEntries(state).filter { statusFilter.matches(it, state.benchmarkStatusByModelId) }
    }
    val systemProviders = remember(visibleEntries, state.minSizeBytes, state.maxSizeBytes) {
        visibleEntries.filterIsInstance<ManagedModelEntry.Resolved>()
            .filter { it.usage.descriptor.systemManaged }
            .sortedBy { it.name.lowercase() }
            .takeIf { state.minSizeBytes == null && state.maxSizeBytes == null }.orEmpty()
    }
    val localEntries = remember(visibleEntries) {
        visibleEntries.filterNot { it is ManagedModelEntry.Resolved && it.usage.descriptor.systemManaged }
    }
    val duplicateNames = remember(visibleEntries) {
        visibleEntries.filterIsInstance<ManagedModelEntry.Resolved>()
            .groupingBy { it.usage.descriptor.displayName }.eachCount().filterValues { it > 1 }.keys
    }
    val allUnresolvedIds = state.unresolved.map { it.bundleId }.toSet()
    val activeSelection = selectedIds.toSet().intersect(allUnresolvedIds) - state.deletingUnresolvedIds
    val visibleUnresolved = visibleEntries.filterIsInstance<ManagedModelEntry.Unresolved>().map { it.usage.bundleId }.toSet()
    if (confirmBulk && activeSelection.isNotEmpty()) {
        val selected = state.unresolved.filter { it.bundleId in activeSelection }
        val bytes = selected.sumOf { it.sizeBytes }
        AlertDialog(
            onDismissRequest = { confirmBulk = false },
            title = { Text("Delete ${activeSelection.size} model folders?") },
            text = {
                Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    Text("Selected files, including selections hidden by filters · ${ByteFormat.format(bytes)}")
                    selected.forEach { Text(it.bundleId) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBulk = false
                    selectedIds = emptyList()
                    viewModel.deleteUnresolved(activeSelection)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmBulk = false }) { Text("Cancel") } },
        )
    }
    if (storageExpanded) OptionsSheet("Model storage and files", onDismiss = { storageExpanded = false }) {
        SupportingText("${ByteFormat.format(state.totalBytes)} managed model files")
        SupportingText("${ByteFormat.format(state.availableRamBytes)} available RAM · ${ByteFormat.format(state.totalRamBytes)} total RAM")
        Text("Active model location", style = MaterialTheme.typography.titleSmall)
        StorageLocationControls(state.storageDescription, state.storageBusy || importing, viewModel::chooseStorage)
        ModelBackupControls(state.storageBusy || importing, hasLocalModels, state.backup, viewModel::backupModels, viewModel::cancelBackup)
        TextButton(onClick = { clipboard.setText(AnnotatedString(buildModelListText(state))) }, enabled = hasLocalModels) { Text("Copy model list") }
    }
    val listState = rememberLazyListState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.gap),
        verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
    ) {
        item(key = "storage-toolbar") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap), verticalArrangement = Arrangement.Center) {
                AddModelMenu(onBrowseHuggingFace, onImportFolder, onImportFiles, enabled = !state.storageBusy && !importing)
                TextButton(onClick = { storageExpanded = !storageExpanded }) {
                    Text("Manage storage")
                }
            }
            if (state.loadingInventory) SupportingText("Reading model inventory…")
            else SupportingText("${ByteFormat.format(state.totalBytes)} managed model files")
            state.storageMessage?.let { SupportingText(it) }
            if (importing) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            importStatus?.let { SupportingText(it) }
            if (state.backup != null && !storageExpanded) {
                TextButton(onClick = { storageExpanded = true }) { Text("View model transfer") }
            }
            state.error?.let {
                TextButton(onClick = { showStorageError = !showStorageError }) {
                    Text(if (showStorageError) "Hide error details" else "Model operation failed · Details", color = MaterialTheme.colorScheme.error)
                }
                if (showStorageError) SelectionContainer { SupportingText(it) }
            }

        }
        if (hasModels) {
            item(key = "model-filters") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InventoryFilter.entries.forEach { option ->
                        FilterChip(selected = statusFilter == option, onClick = { statusFilter = option }, label = { Text(option.label) })
                    }
                }
                if (state.query.isNotBlank() || statusFilter != InventoryFilter.ALL || state.originFilter != null ||
                    state.engineFilter != ManagedEngineFilter.All || state.minSizeBytes != null || state.maxSizeBytes != null
                ) {
                    TextButton(onClick = {
                        statusFilter = InventoryFilter.ALL
                        viewModel.setQuery("")
                        viewModel.clearAdvancedFilters()
                    }) { Text("Reset filters") }
                }
                ManageControls(
                    sort = state.sort,
                    query = state.query,
                    onSortKey = viewModel::setSortKey,
                    onToggleDirection = viewModel::toggleSortDirection,
                    onQuery = viewModel::setQuery,
                    filterState =
                        ManageFilterState(
                            origin = state.originFilter,
                            engine = state.engineFilter,
                            minSizeBytes = state.minSizeBytes,
                            maxSizeBytes = state.maxSizeBytes,
                            availableEngineIds = state.availableEngineIds,
                            hasUnresolved = state.unresolved.isNotEmpty(),
                        ),
                    filterCallbacks =
                        ManageFilterCallbacks(
                            onOrigin = viewModel::setOriginFilter,
                            onEngine = viewModel::setEngineFilter,
                            onSize = viewModel::setSizeFilter,
                            onClear = viewModel::clearAdvancedFilters,
                        ),
                )
            }
        }
        if (visibleUnresolved.isNotEmpty() || activeSelection.isNotEmpty()) {
            item(key = "bulk-delete") {
                FlowRow {
                    if (visibleUnresolved.isNotEmpty()) {
                        TextButton(onClick = { selectedIds = (activeSelection + visibleUnresolved).toList() }) {
                            Text("Select visible unresolved files")
                        }
                    }
                    if (activeSelection.isNotEmpty()) {
                        TextButton(onClick = { selectedIds = emptyList() }) { Text("Clear selection") }
                        TextButton(onClick = { confirmBulk = true }, enabled = canChangeFiles) { Text("Delete selected (${activeSelection.size})") }
                    }
                }
            }
        }
        if (!state.loadingInventory && localEntries.isEmpty() && (systemProviders.isEmpty() || !hasLocalModels)) {
            item(key = "empty-models") {
                SupportingText(if (hasLocalModels) "No managed model files match your filters." else "No managed model files yet.")
            }
        }
        items(localEntries, key = { it.entryKey() }) { entry ->
            when (entry) {
                is ManagedModelEntry.Resolved ->
                    ModelUsageRow(
                        usage = entry.usage,
                        peakRamBytes = state.peakRamByModelId[entry.usage.descriptor.modelId],
                        totalRamBytes = state.totalRamBytes,
                        facts = state.factsByModelId[entry.usage.descriptor.modelId],
                        performance = state.benchmarkStatusByModelId[entry.usage.descriptor.modelId],
                        disambiguate = entry.usage.descriptor.displayName in duplicateNames,
                        isDeleting = entry.usage.descriptor.modelId in state.deletingIds,
                        canChangeFiles = canChangeFiles,
                        onDelete = { viewModel.delete(entry.usage.descriptor.modelId) },
                    )
                is ManagedModelEntry.Unresolved ->
                    UnresolvedUsageRow(
                        unresolved = entry.usage,
                        selected = entry.usage.bundleId in activeSelection,
                        onSelect = { checked ->
                            val id = entry.usage.bundleId
                            selectedIds = (if (checked) activeSelection + id else activeSelection - id).toList()
                        },
                        selectableEngines = state.selectableEngines,
                        isDeleting = entry.usage.bundleId in state.deletingUnresolvedIds,
                        isAssigning = entry.usage.bundleId in state.assigningUnresolvedIds,
                        canChangeFiles = canChangeFiles,
                        onDelete = { viewModel.deleteUnresolved(entry.usage.bundleId) },
                        onAssignEngine = { engineId -> viewModel.assignEngine(entry.usage.bundleId, engineId) },
                    )
            }
        }
        if (systemProviders.isNotEmpty()) {
            item(key = "system-providers") {
                FlowRow {
                    Text("Android TTS providers", style = MaterialTheme.typography.titleMedium)
                    if (onOpenBenchmarks != null) TextButton(onClick = onOpenBenchmarks) { Text("Benchmarks") }
                }
            }
            items(systemProviders, key = { it.entryKey() }) { entry ->
                SystemProviderRow(entry.usage, state.benchmarkStatusByModelId[entry.modelId])
            }
        }
    }
}

@Composable
private fun AddModelMenu(
    onBrowseHuggingFace: () -> Unit,
    onImportFolder: (Uri) -> Unit,
    onImportFiles: (List<Uri>) -> Unit,
    enabled: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(onImportFolder)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) onImportFiles(files)
    }
    Box {
        Button(onClick = { expanded = true }, enabled = enabled) { Text("Add model") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Browse Hugging Face") },
                onClick = {
                    expanded = false
                    onBrowseHuggingFace()
                },
            )
            DropdownMenuItem(
                text = { Text("Import from folder") },
                onClick = {
                    expanded = false
                    importLauncher.launch(null)
                },
            )
            DropdownMenuItem(
                text = { Text("Import model files") },
                onClick = {
                    expanded = false
                    filePicker.launch(arrayOf("*/*"))
                },
            )
        }
    }
}

// A unique LazyColumn key across BOTH entry kinds (issue: a duplicate-key crash already bit this
// app once on the Browse screen's list - see v0.1.12). A resolved model's modelId and an unresolved
// bundle's bundleId live in different id spaces already, but this prefixes them anyway so the two
// can never collide even in the (unexpected) event they ever shared a raw id.
private fun ManagedModelEntry.entryKey(): String =
    when (this) {
        is ManagedModelEntry.Resolved -> "m:${usage.descriptor.modelId}"
        is ManagedModelEntry.Unresolved -> "u:${usage.bundleId}"
    }

/** The Origin/Engine/size-range filter values (issue: downloaded models has only a name filter),
 * bundled so [ManageControls] stays under detekt's parameter-count limit. */
private data class ManageFilterState(
    val origin: Origin?,
    val engine: ManagedEngineFilter,
    val minSizeBytes: Long?,
    val maxSizeBytes: Long?,
    /** Every engine id an installed model actually maps to right now - live, never hardcoded. */
    val availableEngineIds: List<String>,
    /** Whether the "No engine" bucket is worth offering at all (issue: never fabricate a filter
     * option for a bucket that's currently empty). */
    val hasUnresolved: Boolean,
)

/** The filter callbacks, bundled for the same reason as [ManageFilterState]. */
private data class ManageFilterCallbacks(
    val onOrigin: (Origin?) -> Unit,
    val onEngine: (ManagedEngineFilter) -> Unit,
    val onSize: (min: Long?, max: Long?) -> Unit,
    val onClear: () -> Unit,
)

// Sort/filter controls for the downloaded-models list (issue #115, extended by issue: downloaded
// models has only a name filter): a name filter, a sort-key dropdown, an ascending/descending
// toggle, and - behind "More filters" (mirroring HfBrowseScreen's collapsible pattern, issue #106)
// - Origin/Engine dropdowns plus a min/max size range. The ordering/filtering itself is the pure
// [ModelManagementViewModel.visibleEntries]/[com.phonetts.core.registry.ManagedModelListView];
// this only reports the user's choices.
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ManageControls(
    sort: Sort,
    query: String,
    onSortKey: (SortKey) -> Unit,
    onToggleDirection: () -> Unit,
    onQuery: (String) -> Unit,
    filterState: ManageFilterState,
    filterCallbacks: ManageFilterCallbacks,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InventorySearch(query, onQuery, "Filter by name")
        // Both the sort key and the direction use the same outlined-button style (issue #123: they
        // were mismatched - an outlined button next to bare text).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
            ManageSortKeyMenu(sort.key, onSortKey)
            TextButton(onClick = onToggleDirection) { Text(if (sort.ascending) "Ascending" else "Descending") }
            TextButton(onClick = { expanded = true }) {
                val count = listOf(
                    filterState.origin != null, filterState.engine != ManagedEngineFilter.All,
                    filterState.minSizeBytes != null || filterState.maxSizeBytes != null,
                ).count { it }
                Text(if (count == 0) "Filters" else "Filters ($count)")
            }
        }
        if (expanded) OptionsSheet("Downloaded model filters", onDismiss = { expanded = false }) {
            ManageMoreFilters(filterState, filterCallbacks)
        }
    }
}

/** The collapsed-away Origin/Engine/size filters (mirrors HfBrowseScreen's `MoreFilters`, issue
 * #106) - kept in its own composable so the common case (no filter) doesn't pay for laying these
 * out at all. */
@Composable
private fun ManageMoreFilters(
    filterState: ManageFilterState,
    callbacks: ManageFilterCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OriginFilterMenu(filterState.origin, callbacks.onOrigin, Modifier.weight(1f))
            EngineFilterMenu(
                engine = filterState.engine,
                availableEngineIds = filterState.availableEngineIds,
                hasUnresolved = filterState.hasUnresolved,
                onSelect = callbacks.onEngine,
                modifier = Modifier.weight(1f),
            )
        }
        SizeRangeFilterRow(filterState.minSizeBytes, filterState.maxSizeBytes, callbacks.onSize)
        if (isAdvancedFilterActive(filterState)) {
            TextButton(onClick = callbacks.onClear) { Text("Clear filters") }
        }
    }
}

private fun isAdvancedFilterActive(filterState: ManageFilterState): Boolean =
    filterState.origin != null ||
        filterState.engine != ManagedEngineFilter.All ||
        filterState.minSizeBytes != null ||
        filterState.maxSizeBytes != null

/** Origin filter (issue: downloaded models has only a name filter) - choices come from
 * [Origin.entries], the real enum, never a hardcoded pair of strings. */
@Composable
private fun OriginFilterMenu(
    selected: Origin?,
    onSelect: (Origin?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Origin: ${selected?.let(::originLabel) ?: "All"}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("All origins") }, onClick = { expanded = false; onSelect(null) })
            Origin.entries.forEach { origin ->
                DropdownMenuItem(
                    text = { Text(originLabel(origin)) },
                    onClick = {
                        expanded = false
                        onSelect(origin)
                    },
                )
            }
        }
    }
}

/** Engine filter (issue: downloaded models has only a name filter) - choices are the installed
 * models' OWN engine ids ([availableEngineIds], derived live from the catalog, never a hardcoded
 * engine roster) plus a "No engine" bucket offered only while [hasUnresolved] bundles exist. */
@Composable
private fun EngineFilterMenu(
    engine: ManagedEngineFilter,
    availableEngineIds: List<String>,
    hasUnresolved: Boolean,
    onSelect: (ManagedEngineFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Engine: ${engineFilterLabel(engine)}")
        }
        if (expanded) {
            val options = buildList {
                add(ManagedEngineFilter.All)
                availableEngineIds.mapTo(this) { ManagedEngineFilter.Specific(it) }
                if (hasUnresolved) add(ManagedEngineFilter.NoEngine)
            }
            SearchableOptions("Engine", options, engine, ::engineFilterLabel, onDismiss = { expanded = false }, onSelect = onSelect)
        }
    }
}

private fun engineFilterLabel(engine: ManagedEngineFilter): String =
    when (engine) {
        is ManagedEngineFilter.All -> "All"
        is ManagedEngineFilter.NoEngine -> "No engine"
        is ManagedEngineFilter.Specific -> engine.engineId
    }

@Composable
internal fun SizeRangeFilterRow(
    minSizeBytes: Long?,
    maxSizeBytes: Long?,
    onApply: (min: Long?, max: Long?) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    var minMb by rememberSaveable(minSizeBytes, locale) { mutableStateOf(numericBoundText(minSizeBytes, BYTES_PER_MB, locale)) }
    var maxMb by rememberSaveable(maxSizeBytes, locale) { mutableStateOf(numericBoundText(maxSizeBytes, BYTES_PER_MB, locale)) }
    val bounds = remember(minMb, maxMb, locale) { parseNumericBounds(minMb, maxMb, BYTES_PER_MB, locale) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = minMb, onValueChange = { minMb = it }, label = { Text("Min size (MB)") },
                singleLine = true, modifier = Modifier.weight(1f), isError = bounds.error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            OutlinedTextField(
                value = maxMb, onValueChange = { maxMb = it }, label = { Text("Max size (MB)") },
                singleLine = true, modifier = Modifier.weight(1f), isError = bounds.error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        }
        bounds.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = { onApply(bounds.minimum, bounds.maximum) }, enabled = bounds.error == null) { Text("Apply size filter") }
    }
}

@Composable
private fun ManageSortKeyMenu(
    selected: SortKey,
    onSelect: (SortKey) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("Sort: ${selected.label}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortKey.entries.forEach { key ->
                DropdownMenuItem(
                    text = { Text(key.label) },
                    onClick = {
                        expanded = false
                        onSelect(key)
                    },
                )
            }
        }
    }
}

/**
 * One downloaded model, as a two-line row: name, then "Origin - size - ~RAM" (issue #123 - four
 * lines of metadata per row meant only ~3 models fit a screen). A "won't fit this device" warning
 * stays always-visible (it is safety info, not a detail). Everything else - parameter count, RTF,
 * the Open-on-Hugging-Face link - moves behind the row's overflow menu / an expandable Details
 * section, and Delete (the one destructive action) lives in that menu in the error color behind a
 * confirmation dialog rather than as a same-colored button that is the easiest thing to hit.
 */
private enum class InventoryFilter(val label: String) {
    ALL("All downloads"), TESTED("Working"), FAST("RTF < 1"), FAILED("Latest attempt failed"), UNTESTED("Untested"),
    NOT_BENCHMARKED("Not benchmarked"), INCOMPLETE("Incomplete"), UNRESOLVED("Needs attention"), UNSUPPORTED("Unsupported");

    fun matches(entry: ManagedModelEntry, performance: Map<String, ModelPerformance>): Boolean {
        if (this == ALL) return true
        if (entry is ManagedModelEntry.Unresolved) {
            return when (this) {
                UNRESOLVED -> true
                UNSUPPORTED -> entry.usage.problem.unsupported
                INCOMPLETE -> entry.usage.problem.incomplete
                else -> false
            }
        }
        val result = performance[(entry as ManagedModelEntry.Resolved).usage.descriptor.modelId]
        return when (this) {
            TESTED -> VoiceTestFilter.WORKING.matches(result)
            FAST -> result?.fasterThanRealtime == true
            FAILED -> VoiceTestFilter.FAILED.matches(result)
            UNTESTED -> VoiceTestFilter.UNTESTED.matches(result)
            NOT_BENCHMARKED -> VoiceTestFilter.NOT_BENCHMARKED.matches(result)
            else -> false
        }
    }
}

@Composable
private fun SynthesisDetails(usage: ModelUsage, performance: ModelPerformance) {
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    usage.descriptor.voices.forEach { voice ->
        val evidence = performance.evidence[voice.id] ?: return@forEach
        if (evidence.latestSuccess != null || evidence.latestFailure != null) {
            Text(voice.name, style = MaterialTheme.typography.labelMedium)
            listOfNotNull(evidence.latestSuccess, evidence.latestFailure).forEach {
                SupportingText(observationLabel(it, date))
            }
        }
    }
}

private fun observationLabel(observation: SynthesisObservation, date: DateFormat): String {
    val settings = observation.parameters.entries.joinToString(", ") { (name, value) -> "$name=$value" }
    return listOfNotNull(
        observation.failure?.label ?: "Generated successfully",
        observation.operation.lowercase().replaceFirstChar { it.titlecase() },
        date.format(Date(observation.timestampMillis)),
        observation.language,
        settings.takeIf(String::isNotBlank),
    ).joinToString(" · ")
}

@Composable
private fun ManagedModelIdentity(name: String, metadata: String, status: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(name, style = MaterialTheme.typography.titleSmall.copy(lineBreak = LineBreak.Paragraph))
        SupportingText(metadata)
        SupportingText(status)
    }
}

@Composable
private fun SystemProviderRow(usage: ModelUsage, performance: ModelPerformance?) {
    val descriptor = usage.descriptor
    var showVoices by rememberSaveable { mutableStateOf(false) }
    Panel {
        ManagedModelIdentity(descriptor.displayName, "Android-managed storage", performance?.label() ?: "Untested")
        TextButton(onClick = { showVoices = true }) { Text("View ${descriptor.voices.size} voices") }
    }
    if (showVoices) InventorySheet(descriptor.displayName, { showVoices = false }) {
        var query by rememberSaveable { mutableStateOf("") }
        val voices = remember(query, descriptor.voices) {
            descriptor.voices.filter { it.name.contains(query, true) || it.id.contains(query, true) || it.language.contains(query, true) }
        }
        InventorySearch(query, { query = it }, "Search voices")
        LazyColumn(Modifier.weight(1f, fill = false)) {
            if (voices.isEmpty()) item { Text("No voices match your search.") }
            items(voices, key = { it.id }) { voice ->
                androidx.compose.material3.ListItem(
                    headlineContent = { Text(voice.name) },
                    supportingContent = {
                        Text(listOf(performance?.label(voice.id) ?: "Untested", voice.language.takeIf { voice.languageKnown } ?: "Language unknown")
                            .joinToString(" · "))
                    },
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                )
            }
        }
    }
}

@Composable
private fun ModelUsageRow(
    usage: ModelUsage,
    peakRamBytes: Long?,
    totalRamBytes: Long,
    facts: ManageModelFacts?,
    performance: ModelPerformance?,
    disambiguate: Boolean,
    isDeleting: Boolean,
    canChangeFiles: Boolean,
    onDelete: () -> Unit,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current

    Panel {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // mergeDescendants = true (issue #141 rule 3): the name/metadata/disambiguating-id Text
            // nodes announce as ONE TalkBack stop instead of up to three, while the trailing "More
            // actions" IconButton (or the delete spinner) stays a separate, individually reachable node.
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                ManagedModelIdentity(
                    usage.descriptor.displayName,
                    metadataLine(usage, peakRamBytes),
                    performance?.label() ?: "Untested",
                )
                val fileFormats = remember(usage.descriptor.assetPaths) {
                    usage.descriptor.assetPaths.values.map { it.substringAfterLast('.', missingDelimiterValue = "").uppercase() }
                        .filter { it in MODEL_EXTENSIONS }.distinct().map { if (it == "LITERTLM") "LiteRT-LM" else it }
                }
                SupportingText(listOf("Engine ${usage.descriptor.engineId}").plus(fileFormats).joinToString(" · "))
                // Only shown for a name that collides with another row: the unique folder id tells them apart.
                facts?.hfRepoId?.let { SupportingText(it) }
                if (disambiguate) {
                    Text(
                        usage.descriptor.modelId,
                        style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Paragraph),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (isDeleting) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else {
                ModelRowOverflow(
                    repoId = facts?.hfRepoId,
                    detailsShown = showDetails,
                    canChangeFiles = canChangeFiles,
                    onToggleDetails = { showDetails = !showDetails },
                    onOpenHf = { facts?.hfRepoId?.let { uriHandler.openUri(HfEndpoints.modelPageUrl(it)) } },
                    onDelete = { confirmDelete = true },
                )
            }
        }
        wontFitWarning(peakRamBytes, totalRamBytes)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (showDetails) {
            SupportingText(usage.descriptor.modelId)
            usage.descriptor.source?.let { source ->
                SupportingText("Revision ${source.revision}")
                source.variant?.let { SupportingText("Variant $it") }
            }
            ModelFactsBlock(facts)
            if (performance != null) SynthesisDetails(usage, performance)
        }
    }

    if (confirmDelete) {
        DeleteConfirmDialog(
            name = usage.descriptor.displayName,
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

// The compact second line: "Origin - size" plus the estimated RAM when known. RAM sits here so the
// row stays two lines; the won't-fit warning is separate (and always shown) because it is safety info.
private fun metadataLine(
    usage: ModelUsage,
    peakRamBytes: Long?,
): String =
    listOfNotNull(
        modelOrigin(usage.descriptor.manualImport, usage.descriptor.source?.repoId, usage.descriptor.origin),
        ByteFormat.format(usage.sizeBytes),
        // Always an estimate now (the a-priori per-engine figure), so it says so - the previous number
        // was silently a whole-process measurement for benchmarked models (issue #123).
        peakRamBytes?.let { "~${ByteFormat.format(it)} RAM est." },
    ).joinToString(" · ")

/** The row's overflow menu: Details toggle, Open on Hugging Face (when a repo id is known), Delete. */
@Composable
private fun ModelRowOverflow(
    repoId: String?,
    detailsShown: Boolean,
    canChangeFiles: Boolean,
    onToggleDetails: () -> Unit,
    onOpenHf: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(if (detailsShown) "Hide details" else "Details") },
                onClick = {
                    expanded = false
                    onToggleDetails()
                },
            )
            if (repoId != null) {
                DropdownMenuItem(
                    text = { Text("Open on Hugging Face") },
                    onClick = {
                        expanded = false
                        onOpenHf()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Delete", color = if (canChangeFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                enabled = canChangeFiles,
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

/** Confirm before deleting - the destructive action should not fire on a single stray tap (issue #123). */
@Composable
private fun DeleteConfirmDialog(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete model?") },
        text = { Text("Remove \"$name\" and its files from this device?") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * The expandable per-model detail block: RTF and parameter-count lines, each labeled "measured" or
 * "estimated" so the user never mistakes a formula guess for a real benchmark. Nothing here is a
 * per-model literal - every value comes from [ManageModelFacts]
 * ([com.phonetts.core.model.InstalledModelFacts], CLAUDE.md rule 1). Renders nothing when [facts]
 * isn't available yet (e.g. mid-refresh). Open-on-Hugging-Face moved to the row overflow menu.
 */
@Composable
private fun ModelFactsBlock(facts: ManageModelFacts?) {
    if (facts == null) return
    paramCountLine(facts)?.let { SupportingText(it) }
    realtimeLine(facts)?.let { SupportingText(it) }
    facts.peakRamBytes?.takeIf { facts.ramIsMeasured }?.let {
        SupportingText("${ByteFormat.format(it)} observed peak process memory")
    }
}

private fun paramCountLine(facts: ManageModelFacts): String? {
    val count = facts.paramCount ?: return null
    return "Approx. ${CountFormat.formatParamCount(count)} parameters (from installed file size)"
}

private fun realtimeLine(facts: ManageModelFacts): String? {
    val multiple = facts.realtimeMultiple?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val label = if (facts.realtimeIsMeasured) "default-voice benchmark" else "estimate"
    val speed = if (multiple < 0.05) "<0.1" else "%.1f".format(multiple)
    return "${speed}× real time ($label)"
}

// Issue #8/bug #6: a downloaded bundle no engine claimed - shown honestly instead of vanishing as
// if it were never fetched, and worded to head off the natural (wrong) assumption that a bundle
// with no engine must mean a failed/incomplete download that needs redoing. It's already fully on
// disk (that's what [unresolved.sizeBytes] is showing); redownloading the same bytes changes
// nothing without a matching engine.
//
// Bug #1: this used to offer no way to actually pick an engine - the resolver's documented
// fail-closed fallback ("ask the user") had nothing on this screen that could drive it, so a user
// who saw "pick an engine" had no button to press. [selectableEngines] (the SAME registered set
// autodetection already checked - SSOT, nothing named here) now backs a real picker: choosing one
// runs [onAssignEngine], which hands the bundle to that engine's forcedMatch. This is still not
// "guessing" (rule 4 stands) - it is the user, not the app, making the call.
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun UnresolvedUsageRow(
    unresolved: UnresolvedModelUsage,
    selected: Boolean,
    onSelect: (Boolean) -> Unit,
    selectableEngines: List<SelectableEngine>,
    isDeleting: Boolean,
    isAssigning: Boolean,
    canChangeFiles: Boolean,
    onDelete: () -> Unit,
    onAssignEngine: (engineId: String) -> Unit,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Panel {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = onSelect,
                enabled = !isDeleting,
                modifier = Modifier.semantics {
                    contentDescription = "Select ${unresolved.source?.repoId ?: unresolved.bundleId}"
                },
            )
            ManagedModelIdentity(
                unresolved.source?.repoId ?: unresolved.bundleId,
                "${modelOrigin(unresolved.manualImport, unresolved.source?.repoId)} · ${ByteFormat.format(unresolved.sizeBytes)}",
                unresolved.problem.label,
                Modifier.weight(1f),
            )
            DeleteControl(isDeleting, canChangeFiles) { confirmDelete = true }
        }
        FlowRow {
            EngineAssignmentControl(selectableEngines, isAssigning, canChangeFiles, onAssignEngine)
            TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide details" else "Details") }
        }
        if (showDetails) {
            SupportingText(unresolved.problem.troubleshooting())
            ModelFileReferenceAction()
            SelectionContainer {
                Column {
                    unresolved.source?.let { source ->
                        SupportingText("Revision ${source.revision}")
                        source.variant?.let { SupportingText("Variant $it") }
                    }
                    SupportingText(unresolved.reason)
                }
            }
        }
    }
    if (confirmDelete) {
        DeleteConfirmDialog(
            unresolved.bundleId,
            onConfirm = { confirmDelete = false; onDelete() },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * The manual "pick an engine" affordance for an unresolved row (bug #1). Renders nothing when there
 * are no [selectableEngines] to offer (e.g. no engines registered at all) rather than a dead-end
 * button. Shows a spinner in place of the picker button while [isAssigning] this row.
 */
@Composable
private fun EngineAssignmentControl(
    selectableEngines: List<SelectableEngine>,
    isAssigning: Boolean,
    canChangeFiles: Boolean,
    onAssignEngine: (engineId: String) -> Unit,
) {
    if (selectableEngines.isEmpty()) return
    if (isAssigning) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp))
            Text("Assigning engine…", style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    var menuExpanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { menuExpanded = true }, enabled = canChangeFiles) { Text("Configure engine") }
    if (menuExpanded && canChangeFiles) SearchableOptions<SelectableEngine?>(
        title = "Choose engine",
        options = selectableEngines,
        selected = null,
        label = { it?.displayName.orEmpty() },
        searchText = { "${it?.id.orEmpty()} ${it?.displayName.orEmpty()}" },
        onDismiss = { menuExpanded = false },
        onSelect = { engine -> engine?.let { onAssignEngine(it.id) } },
    )
}

// A warning shown ONLY when the model genuinely can't physically fit this device - its estimated peak
// exceeds TOTAL RAM, not merely whatever happens to be free right now (a tight-but-possible 3.5 GB
// model on a 4 GB phone never warns). [DeviceRamFit] is the single source of truth for that call, no
// "tight"/tier language here. null (no warning) when it fits or no estimate exists. The estimate
// itself is shown compactly in the row's metadata line.
private fun wontFitWarning(peakRamBytes: Long?, totalRamBytes: Long): String? {
    if (peakRamBytes == null) return null
    if (!DeviceRamFit.modelExceedsDeviceRam(peakRamBytes, totalRamBytes)) return null
    return "Insufficient RAM estimate · Requires about ${ByteFormat.format(peakRamBytes)}. Choose a smaller variant."
}

@Composable
private fun DeleteControl(isDeleting: Boolean, enabled: Boolean, onDelete: () -> Unit) {
    if (isDeleting) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
        return
    }
    OutlinedButton(onClick = onDelete, enabled = enabled) { Text("Delete") }
}

private fun originLabel(origin: Origin): String = origin.label

private fun modelOrigin(manualImport: Boolean, repo: String?, origin: Origin? = null): String = when {
    manualImport -> "Manual import"
    repo != null -> "Hugging Face"
    origin == Origin.SIDELOADED -> "Manually assigned engine"
    else -> "Local files · Origin unknown"
}

/**
 * A plain-text listing of the downloaded models for the "Copy list" button (issue #98, extending
 * the original "no way to copy the list of downloaded models"). Each resolved model's line carries
 * whatever [ManageModelFacts] knows for it (HF link, est. RAM, param count, measured/estimated
 * RTF), and each downloaded-but-unclaimed bundle carries a best-effort HF link too - the whole
 * point of listing it is letting the user click through to what didn't resolve. Headed by the
 * count and grand total size. The actual formatting is pure logic in [ModelListExport] (`:core`,
 * no Android deps) so it's unit-testable on a plain JVM; this function only maps the screen's own
 * state into that call - no model fact is re-hardcoded here (CLAUDE.md rule 1).
 */
private fun buildModelListText(state: ModelManagementViewModel.UiState): String {
    val resolved = state.usage.filterNot { it.descriptor.systemManaged }.map { ExportableModel.from(it, state.factsByModelId[it.descriptor.modelId]) }
    return ModelListExport.build(resolved, state.unresolved)
}

// The size-range filter is entered/shown in MB, same as HfBrowseScreen's own size filter, and
// converted to raw bytes only on Apply (issue: downloaded models has only a name filter).
private const val BYTES_PER_MB = 1024L * 1024L

private val MODEL_EXTENSIONS = setOf("ONNX", "GGUF", "PTE", "TFLITE", "LITERTLM", "SAFETENSORS", "PT", "PTH", "NEMO")
