package com.phonetts.app.hf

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.theme.Panel
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.OptionsSheet
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.store.ErrorLogEntry
import com.phonetts.core.download.hf.DiagnosticsEntry
import com.phonetts.core.download.hf.DownloadDiagnosticsLog
import com.phonetts.core.download.hf.DiagnosticsKind
import com.phonetts.core.download.hf.HfDownloadProgress
import com.phonetts.core.download.hf.HfEngineClassifier
import com.phonetts.core.download.hf.HfFileFormat
import com.phonetts.core.download.hf.HfInstalledFilter
import com.phonetts.core.download.hf.HfLanguages
import com.phonetts.core.download.hf.HfModelSummary
import com.phonetts.core.download.hf.HfQuantizedDownloadPlan
import com.phonetts.core.download.hf.HfSizeEstimate
import com.phonetts.core.download.hf.HfSizeEstimator
import com.phonetts.core.download.hf.HfSizeParamFilter
import com.phonetts.core.download.hf.HfSortOption
import com.phonetts.core.download.hf.HfSupportedFilter
import com.phonetts.core.download.hf.ModelSpeedEstimate
import com.phonetts.core.download.hf.QuantizationVariant
import com.phonetts.core.download.hf.RunCompatibility
import com.phonetts.core.download.hf.needsRtf
import com.phonetts.core.download.hf.needsSize
import com.phonetts.core.format.ByteFormat
import com.phonetts.core.format.CountFormat
import com.phonetts.core.registry.NO_ENGINE_YET_LABEL
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToLong

/**
 * Browse Hugging Face text-to-speech models and download one. The whole screen is derived from the
 * catalog + the resolver - it hardcodes no model. A downloaded repo the resolver can't identify
 * still lands in the catalog via the user-pick fallback (spec §6.2), so "browse everything" degrades
 * gracefully instead of failing.
 *
 * Layout: search box at the very top, then sort/filter controls (issue #6, choices derived from the
 * current results), then the live results, then the curated one-tap "Recommended" models - all in
 * one scrolling list. More than one row can download at once (issue #2): each row tracks its own
 * progress instead of the whole screen being locked to a single in-flight download. Errors - search
 * or download - are retained for the session and readable/copyable from the "Errors" button rather
 * than only flashing by (issue #3), and the inline banner itself is dismissible (bug #2) without
 * losing that retained log.
 *
 * Sort/filter recompute (bug #3): [displayedResults]/[availableTags] are `remember`-cached keyed on
 * exactly the state fields they read (`results`/`sort`/`tagFilter`), not recomputed on every
 * recomposition. Without that, any unrelated state change - most commonly a download's
 * bytes/files-progress tick, which can fire many times a second per in-flight download (issue #2
 * allows several at once) - replaces the whole [HfBrowseUiState] and forces `collectAsState` to
 * recompose this screen, re-sorting/re-filtering and re-flattening tags from scratch every time.
 * That alone is wasted work; it got worse because the filter row's callbacks were passed as bare
 * `viewModel::method` references, which Kotlin allocates fresh on every call - an unstable lambda
 * that defeats Compose's skip check, so the dropdown's own composable (and, if it happened to be
 * open, its full item list) re-composed on every one of those ticks too. On the target budget
 * hardware (4 GB RAM, no NPU) that steady drip of small-but-frequent allocations and recompositions
 * is enough GC/main-thread pressure that a tap's input event sits behind a backlog of pending frames
 * instead of being handled promptly - which reads as the dropdown "doing nothing" until a click
 * happens to land in a gap. The fix here is the `remember` scoping below plus `remember`-wrapped
 * stable callbacks - the dropdown's own open/close state was always local and cheap; it only *looked*
 * unresponsive because the main thread was busy with unrelated work.
 */
private enum class BrowseCatalog(val label: String) {
    HUGGING_FACE("Hugging Face"), RECOMMENDED("Recommended"), PIPER("Piper voices"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HfBrowseScreen(viewModel: HfBrowseViewModel, onOpenDownloads: (() -> Unit)? = null) {
    val state by viewModel.state.collectAsState()
    val catalogRevision by viewModel.modelCatalogRevision.collectAsState()
    val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
    val focusManager = LocalFocusManager.current
    val log by viewModel.errors.collectAsState()
    val errors = remember(log) { log.filter { it.source == HfBrowseViewModel.DURABLE_ERROR_SOURCE } }
    val diagnostics = remember(log) { DownloadDiagnosticsLog.fromErrors(log) }
    var licenseTarget by remember { mutableStateOf<ModelLicenseTarget?>(null) }
    licenseTarget?.let {
        ModelLicenseDialog(it, load = viewModel::modelLicense, onClose = { licenseTarget = null })
    }
    var showErrorLog by remember { mutableStateOf(false) }
    var showDiagnosticsLog by remember { mutableStateOf(false) }

    // Rate-limit cooldown ticker (issue #103): drives the live countdown and re-enables Search /
    // "Load more" the moment the cooldown lifts, without polling on every frame - the loop only runs
    // while a cooldown is actually active.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.rateLimitedUntilMs) {
        while (System.currentTimeMillis() < state.rateLimitedUntilMs) {
            nowMs = System.currentTimeMillis()
            delay(RATE_LIMIT_TICK_MS)
        }
        nowMs = System.currentTimeMillis()
    }
    val rateLimited = state.isRateLimited(nowMs)
    val cooldownSeconds = ((state.rateLimitedUntilMs - nowMs) / MILLIS_PER_SECOND).coerceAtLeast(0)

    // Wrapped in `remember(viewModel)` so the SAME lambda instance is passed on every
    // recomposition (a bare `viewModel::onSortChange` reference allocates a new one each time,
    // which is exactly the unstable-lambda half of the bug #3 root cause described above).
    val callbacks =
        remember(viewModel) {
            FilterCallbacks(
                onSort = viewModel::onSortChange,
                onTag = viewModel::onTagFilterChange,
                onLanguage = viewModel::onLanguageFilterChange,
                onInstalled = viewModel::onInstalledFilterChange,
                onSize = viewModel::onSizeFilterChange,
                onSupported = viewModel::onSupportedFilterChange,
                onFormat = viewModel::onFormatFilterChange,
                onEngine = viewModel::onEngineFilterChange,
                onMinRealtime = viewModel::onMinRealtimeMultipleChange,
                onReset = viewModel::clearFilters,
            )
        }
    // All keyed on only the fields they actually depend on - NOT recomputed on every
    // recomposition (e.g. a download-progress tick), which was the other half of bug #3.
    val menus =
        FilterMenus(
            tags = remember(state.results) { viewModel.availableTags(state) },
            languages = remember(state.results) { viewModel.availableLanguages(state) },
            formats = remember(state.fileFormats) { viewModel.availableFormats(state) },
            engines = remember(state.results) { viewModel.availableEngines(state) },
        )
    // Also keyed on sizeEstimates/sizeFilter (unlike the sort/tag-only keys before size/param
    // sort+filter existed) so a size arriving after this composition - or the user setting a
    // size/param bound - actually reorders/refilters the list. Safe perf-wise despite bug #3's
    // "don't recompute on every tick" lesson: sizeEstimates changes at most once per row (each
    // repo's size resolves once and is cached), never the many-times-a-second cadence a
    // download's byte progress produces. Also keyed on installedFilter (issue: installed filter)
    // and downloads.keys (NOT the whole downloads map - its values tick many times a second
    // mid-download, which is exactly the bug #3 perf trap this function's kdoc warns about).
    // Installed-ness is read live off the catalog, not stored in state; a download STARTING or
    // FINISHING is exactly when it can have changed, and that's precisely when the key set
    // changes, so it's a cheap, correct invalidation signal without polling the catalog every
    // recomposition.
    val displayedResults =
        remember(
            state.results,
            state.sort,
            state.tagFilter,
            state.sizeEstimates,
            state.modelEstimates,
            catalogRevision,
            benchmarkRevision,
            state.sizeFilter,
            state.installedFilter,
            state.downloads.keys,
            // Advanced filters (issue #107): compatibility/fileFormats arrive per row (once each,
            // like sizeEstimates - not the per-tick cadence bug #3 warns about), and the four
            // filter *choices* change only on user action, so keying on them is cheap and correct.
            advancedFilterKey(state),
        ) {
            viewModel.displayedResults(state)
        }
    // Same rationale as displayedResults above: only recomputed when the query or the fetched
    // voice list itself actually changes, not on every unrelated state tick (e.g. a download's
    // progress). state.piperVoices starts empty and fills in once (see loadPiperVoices()).
    val filteredPiperVoices =
        remember(state.piperVoices, state.piperVoiceQuery) {
            viewModel.filterPiperVoices(state.piperVoices, state.piperVoiceQuery)
        }
    var catalog by rememberSaveable { mutableStateOf(BrowseCatalog.HUGGING_FACE) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.gap),
        verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
    ) {
        item(key = "catalog-sources") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowseCatalog.entries.forEach { source ->
                    FilterChip(
                        selected = catalog == source,
                        onClick = {
                            catalog = source
                            if (source == BrowseCatalog.PIPER && !state.piperVoicesExpanded) {
                                viewModel.onPiperVoicesExpandedChange(true)
                            }
                        },
                        label = { Text(source.label) },
                    )
                }
            }
        }
        item(key = "browse-controls") {
            if (catalog == BrowseCatalog.HUGGING_FACE) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Search Hugging Face") },
                    trailingIcon = {
                        IconButton(
                            onClick = { focusManager.clearFocus(); viewModel.search() },
                            enabled = !state.loading && !rateLimited,
                        ) { Icon(Icons.Filled.Search, "Search") }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(); viewModel.search() }),
                )
                FiltersPanel(state, callbacks, menus)
            }
            if (rateLimited) RateLimitNotice(cooldownSeconds)
            BrowseHeader(downloads = state.downloads, queuedIds = state.queuedDownloadIds)
            state.error?.let { message ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        modifier = Modifier.weight(1f),
                        maxLines = ERROR_BANNER_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    IconButton(onClick = viewModel::dismissError) { Icon(Icons.Filled.Close, "Dismiss error") }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
                if (errors.isNotEmpty()) {
                    TextButton(onClick = { showErrorLog = true }) { Text("Errors (${errors.size})") }
                }
                if (diagnostics.isNotEmpty()) {
                    TextButton(onClick = { showDiagnosticsLog = true }) { Text("Download log (${diagnostics.size})") }
                }
                if (state.failedDownloadIds.isNotEmpty()) {
                    TextButton(onClick = viewModel::resumeFailedDownloads) {
                        Text("Resume downloads (${state.failedDownloadIds.size})")
                    }
                }
            }
            if (state.loading && catalog == BrowseCatalog.HUGGING_FACE) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (catalog == BrowseCatalog.RECOMMENDED) {
            items(viewModel.recommended, key = { "rec:${it.id}" }) { model ->
                RecommendedRow(
                    model = model,
                    progress = state.downloads[model.id],
                    queued = model.id in state.queuedDownloadIds,
                    localStatus = remember(model.id, catalogRevision) { viewModel.localStatus(model.id) },
                    actions =
                        RowActions(
                            onDownload = { viewModel.downloadBuiltIn(model) },
                            onCancel = { viewModel.cancelDownload(model.id) },
                            onLicense = { licenseTarget = ModelLicenseTarget(model.displayName, model.repoId) },
                        ),
                    failed = model.id in state.failedDownloadIds,
                )
            }
        }

        if (catalog == BrowseCatalog.PIPER) {
            if (state.piperVoicesLoading) {
                item(key = "piper-voices-loading") {
                    Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                        CircularProgressIndicator()
                    }
                }
            }
            state.piperVoicesError?.let { message ->
                item(key = "piper-voices-error") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = viewModel::loadPiperVoices) { Text("Retry") }
                    }
                }
            }
            if (state.piperVoices.isNotEmpty()) {
                item(key = "piper-voices-search") {
                    PiperVoiceSearchField(state.piperVoiceQuery, viewModel::onPiperVoiceQueryChange)
                }
                items(filteredPiperVoices, key = { "piper:${it.id}" }) { voice ->
                    RecommendedRow(
                        model = voice,
                        progress = state.downloads[voice.id],
                        queued = voice.id in state.queuedDownloadIds,
                        localStatus = remember(voice.id, catalogRevision) { viewModel.localStatus(voice.id) },
                        actions =
                            RowActions(
                                onDownload = { viewModel.downloadBuiltIn(voice) },
                                onCancel = { viewModel.cancelDownload(voice.id) },
                                onLicense = { licenseTarget = ModelLicenseTarget(voice.displayName, voice.repoId) },
                            ),
                        failed = voice.id in state.failedDownloadIds,
                    )
                }
                if (filteredPiperVoices.isEmpty()) {
                    item(key = "piper-voices-empty") {
                        Text(
                            "No Piper voices match \"${state.piperVoiceQuery}\".",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (catalog == BrowseCatalog.HUGGING_FACE) {
            if (!state.loading && displayedResults.isEmpty()) {
                item(key = "empty-results") { SupportingText("No Hugging Face results match these search settings.") }
            }
            if (displayedResults.isNotEmpty()) {
                item(key = "results-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider()
                        SectionHeading("Hugging Face results")
                        // Honest labeling (issue #104): a size/param/RTF sort only reorders the
                        // most-downloaded prefix loaded so far - HF is always queried by downloads, so
                        // a globally-smallest/fastest model that hasn't been paged in can't appear yet.
                        PrefixSortNotice(
                            sort = state.sort,
                            canLoadMore = state.canLoadMore,
                            loaded = displayedResults.size,
                        )
                    }
                }
            }
            items(displayedResults, key = { "hf:${it.id}" }) { model ->
                ModelRow(
                    model = model,
                    progress = state.downloads[model.id],
                    queued = model.id in state.queuedDownloadIds,
                    localStatus = remember(model.id, catalogRevision) { viewModel.localStatus(model.id) },
                    compatibility = state.compatibility[model.id],
                    formats = state.fileFormats[model.id].orEmpty(),
                    reviewing = state.reviewingId == model.id,
                    canReview = state.reviewingId == null,
                    failed = model.id in state.failedDownloadIds,
                    sizeState =
                        SizeState(
                            estimate = state.sizeEstimates[model.id],
                            loading = model.id in state.sizeLoading,
                            onLoad = { viewModel.loadSize(model.id) },
                            hasVariants = model.id in state.variantRepositories,
                            modelEstimate = state.modelEstimates[model.id],
                        ),
                    actions =
                        RowActions(
                            onDownload = { viewModel.download(model) },
                            onCancel = { viewModel.cancelDownload(model.id) },
                            onLicense = { licenseTarget = ModelLicenseTarget(model.id.substringAfterLast('/'), model.id, model.tags) },
                        ),
                )
            }
            // Pagination (issue: Browse "Load more"): appears once the last-fetched page came back
            // full (state.canLoadMore - see HfBrowseViewModel.search/loadMore) and disappears once a
            // short page proves the Hub has nothing further for this query. Its own row so it always
            // sits after every fetched result, never interleaved mid-list.
            if (state.canLoadMore || state.loadingMore) {
                item(key = "load-more") {
                    LoadMoreRow(
                        loading = state.loadingMore,
                        rateLimited = rateLimited,
                        cooldownSeconds = cooldownSeconds,
                        onLoadMore = viewModel::loadMore,
                    )
                }
            }
        }
    }

    state.variantChoice?.let { choice ->
        VariantPicker(
            choice = choice,
            onPick = viewModel::chooseVariant,
            onDismiss = viewModel::cancelVariantChoice,
        )
    }

    state.downloadReview?.let { review ->
        DownloadReviewDialog(review, viewModel.deviceTotalRamBytes, viewModel::confirmDownload, viewModel::cancelDownloadReview)
    }

    if (showErrorLog) {
        ErrorLogDialog(errors = errors, onDismiss = { showErrorLog = false })
    }

    if (showDiagnosticsLog) {
        DiagnosticsLogDialog(
            entries = diagnostics,
            failedIds = state.failedDownloadIds,
            onResolve = { issue ->
                showDiagnosticsLog = false
                when {
                    issue.kind == DiagnosticsKind.NO_ENGINE_YET -> onOpenDownloads?.invoke()
                    issue.modelId in state.failedDownloadIds -> viewModel.resumeFailedDownload(issue.modelId)
                    else -> {
                        catalog = BrowseCatalog.HUGGING_FACE
                        viewModel.onQueryChange(issue.modelId)
                        viewModel.search()
                    }
                }
            },
            canOpenDownloads = onOpenDownloads != null,
            onClear = viewModel::clearDiagnostics,
            onDismiss = { showDiagnosticsLog = false },
        )
    }
}

/** The remembered, stable filter callbacks (bug #3: bare `viewModel::method` refs allocate a fresh
 * lambda each recomposition, defeating Compose's skip check). Bundled so [FiltersPanel] stays under
 * detekt's parameter limit. */
private data class FilterCallbacks(
    val onSort: (HfSortOption) -> Unit,
    val onTag: (String?) -> Unit,
    val onLanguage: (String?) -> Unit,
    val onInstalled: (HfInstalledFilter) -> Unit,
    val onSize: (HfSizeParamFilter) -> Unit,
    val onSupported: (HfSupportedFilter) -> Unit,
    val onFormat: (HfFileFormat?) -> Unit,
    val onEngine: (String?) -> Unit,
    val onMinRealtime: (Double?) -> Unit,
    val onReset: () -> Unit,
)

/** The filter menus' derived choices (tags/languages/formats/engines) - every one computed from the
 * current results, never a hardcoded list (issue #6/#107). Bundled for the same reason as
 * [FilterCallbacks]. */
private data class FilterMenus(
    val tags: List<String>,
    val languages: List<String>,
    val formats: List<HfFileFormat>,
    val engines: List<String>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiltersPanel(state: HfBrowseUiState, callbacks: FilterCallbacks, menus: FilterMenus) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active = listOf(
        state.languageFilter != null, state.tagFilter != null, state.sizeFilter.isActive,
        state.installedFilter != HfInstalledFilter.ALL, state.supportedFilter != HfSupportedFilter.ALL,
        state.formatFilter != null, state.engineFilter != null, state.minRealtimeMultiple != null,
    ).count { it }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
        DropdownBox(label = "Sort", value = sortLabel(state.sort), showLabel = false) { dismiss ->
            HfSortOption.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(sortLabel(option)) },
                    onClick = { callbacks.onSort(option); dismiss() },
                )
            }
        }
        if (menus.languages.isNotEmpty()) {
            LanguageFilterDropdown(state.languageFilter, menus.languages, callbacks.onLanguage)
        }
        TextButton(onClick = { expanded = true }) { Text(if (active == 0) "Filters" else "Filters ($active)") }
    }
    if (expanded) OptionsSheet("Hugging Face filters", onDismiss = { expanded = false }) {
        MoreFilters(state, callbacks, menus)
        TextButton(onClick = callbacks.onReset, enabled = active > 0) { Text("Reset filters") }
    }
}

/** The collapsed-away filter controls (issue #106/#107) - kept in its own composable so [FiltersPanel]
 * stays small and the whole set only enters composition when the user opens it. */
@Composable
private fun MoreFilters(
    state: HfBrowseUiState,
    callbacks: FilterCallbacks,
    menus: FilterMenus,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InstalledFilterDropdown(state.installedFilter, callbacks.onInstalled, Modifier.fillMaxWidth())
        SupportedFilterDropdown(state.supportedFilter, callbacks.onSupported, Modifier.fillMaxWidth())
        if (menus.formats.isNotEmpty()) {
            FormatFilterDropdown(state.formatFilter, menus.formats, callbacks.onFormat, Modifier.fillMaxWidth())
        }
        if (menus.engines.isNotEmpty()) {
            EngineFilterDropdown(state.engineFilter, menus.engines, callbacks.onEngine, Modifier.fillMaxWidth())
        }
        if (menus.tags.isNotEmpty()) {
            TagFilterDropdown(state.tagFilter, menus.tags, callbacks.onTag)
        }
        RtfSliderRow(state.minRealtimeMultiple, callbacks.onMinRealtime)
        SizeParamFilterRow(filter = state.sizeFilter, onFilterChange = callbacks.onSize)
    }
}

/** "Supported" filter (issue #107) - keeps only results whose fetched file tree classifies to the
 * chosen [RunCompatibility] (see [com.phonetts.core.download.hf.HfSupportedFilters]). */
@Composable
private fun SupportedFilterDropdown(
    supportedFilter: HfSupportedFilter,
    onSupportedFilterChange: (HfSupportedFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    DropdownBox(label = "Compatibility", value = supportedFilterLabel(supportedFilter), modifier = modifier) { dismiss ->
        HfSupportedFilter.entries.forEach { option ->
            DropdownMenuItem(
                text = { Text(supportedFilterLabel(option)) },
                onClick = { onSupportedFilterChange(option); dismiss() },
            )
        }
    }
}

/** Format/Type filter (issue #107) - choices are the formats actually present across fetched file
 * trees (GGUF/safetensors/ONNX/MLX/CoreML/tflite/NeMo/PyTorch), derived from data. */
@Composable
private fun FormatFilterDropdown(
    formatFilter: HfFileFormat?,
    availableFormats: List<HfFileFormat>,
    onFormatFilterChange: (HfFileFormat?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val value = formatFilter?.let(::formatLabel) ?: "All formats"
    DropdownBox(label = "Format", value = value, modifier = modifier) { dismiss ->
        DropdownMenuItem(text = { Text("All formats") }, onClick = { onFormatFilterChange(null); dismiss() })
        availableFormats.forEach { format ->
            DropdownMenuItem(
                text = { Text(formatLabel(format)) },
                onClick = { onFormatFilterChange(format); dismiss() },
            )
        }
    }
}

/** Engine-type filter (issue #107) - each registered engine a current result maps to, plus "Other"
 * for unrecognized bundles (see [HfEngineClassifier]); choices come from the live registry, not a
 * hardcoded model list. */
@Composable
private fun EngineFilterDropdown(
    engineFilter: String?,
    availableEngines: List<String>,
    onEngineFilterChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    DropdownBox(label = "Engine", value = engineFilter ?: "All engines", modifier = modifier) { dismiss ->
        DropdownMenuItem(text = { Text("All engines") }, onClick = { onEngineFilterChange(null); dismiss() })
        availableEngines.forEach { engine ->
            DropdownMenuItem(text = { Text(engine) }, onClick = { onEngineFilterChange(engine); dismiss() })
        }
    }
}

/** RTF slider (issue #107) - an estimated minimum "faster than real-time" multiple (from the size
 * estimate, labeled as such). 0 clears the filter (null). */
@Composable
private fun RtfSliderRow(
    minMultiple: Double?,
    onMinRealtimeChange: (Double?) -> Unit,
) {
    val label =
        if (minMultiple == null) {
            "Estimated generation throughput · any"
        } else {
            "Estimated generation throughput · ~${formatRealtimeMultiple(minMultiple)}× real time or faster"
        }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(
            value = (minMultiple ?: 0.0).toFloat().coerceIn(0f, RTF_SLIDER_MAX),
            onValueChange = { onMinRealtimeChange(if (it <= 0f) null else it.toDouble()) },
            valueRange = 0f..RTF_SLIDER_MAX,
        )
        SupportingText(if (minMultiple == null) "Includes unknown estimates" else "Unknown estimates hidden")
    }
}

/** "Installed"/"Not downloaded"/"All" filter (issue: installed/not-installed filter) - the three
 * choices are fixed since installed-ness is a device fact rather than data derived per-search, but
 * the underlying membership itself is always read live from the local catalog (never cached here). */
@Composable
private fun InstalledFilterDropdown(
    installedFilter: HfInstalledFilter,
    onInstalledFilterChange: (HfInstalledFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    DropdownBox(label = "Show", value = installedFilterLabel(installedFilter), modifier = modifier) { dismiss ->
        HfInstalledFilter.entries.forEach { option ->
            DropdownMenuItem(
                text = { Text(installedFilterLabel(option)) },
                onClick = { onInstalledFilterChange(option); dismiss() },
            )
        }
    }
}

/** Language filter (issue: many models are multilingual, user mostly wants English) - choices from
 * [HfLanguages.availableLanguages] over the current results, shown by their friendly name. */
@Composable
private fun LanguageFilterDropdown(
    languageFilter: String?,
    availableLanguages: List<String>,
    onLanguageFilterChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val value = languageFilter?.let { HfLanguages.displayName(it) } ?: "All languages"
    DropdownBox(label = "Language", value = value, modifier = modifier, showLabel = false) { dismiss ->
        var search by remember { mutableStateOf("") }
        OutlinedTextField(
            value = search, onValueChange = { search = it }, label = { Text("Find a language") },
            singleLine = true, modifier = Modifier.padding(horizontal = 12.dp),
        )
        DropdownMenuItem(text = { Text("All languages") }, onClick = { onLanguageFilterChange(null); dismiss() })
        availableLanguages.filter { it.contains(search, true) || HfLanguages.displayName(it).contains(search, true) }.forEach { code ->
            DropdownMenuItem(
                text = { Text(HfLanguages.displayName(code)) },
                onClick = { onLanguageFilterChange(code); dismiss() },
            )
        }
    }
}

/** Tag filter - the trimmed, frequency-ranked tag set (issue: tag filter slow); see
 * [HfResultsView.frequentTags]. Full width since it sits on its own row. */
@Composable
private fun TagFilterDropdown(
    tagFilter: String?,
    availableTags: List<String>,
    onTagFilterChange: (String?) -> Unit,
) {
    DropdownBox(label = "Filter by tag", value = tagFilter ?: "All tags", modifier = Modifier.fillMaxWidth()) { dismiss ->
        DropdownMenuItem(text = { Text("All tags") }, onClick = { onTagFilterChange(null); dismiss() })
        availableTags.forEach { tag ->
            DropdownMenuItem(text = { Text(tag) }, onClick = { onTagFilterChange(tag); dismiss() })
        }
    }
}

@Composable
private fun DropdownBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    menuContent: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.heightIn(min = PhoneTtsLayout.touchTarget)
                .semantics { contentDescription = "$label: $value" },
        ) {
            Text(if (showLabel) "$label: $value" else value, Modifier.weight(1f, fill = false))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            menuContent { expanded = false }
        }
    }
}

private fun sortLabel(option: HfSortOption): String =
    when (option) {
        HfSortOption.RELEVANCE -> "Relevance"
        HfSortOption.MOST_DOWNLOADS -> "Most downloads"
        HfSortOption.MOST_LIKES -> "Most likes"
        HfSortOption.NAME_ASC -> "Name (A-Z)"
        HfSortOption.LARGEST_SIZE -> "Largest size"
        HfSortOption.SMALLEST_SIZE -> "Smallest size"
        HfSortOption.MOST_PARAMS -> "Most params (est.)"
        HfSortOption.FEWEST_PARAMS -> "Fewest params (est.)"
        HfSortOption.FASTEST_RTF -> "Fastest (measured)"
        HfSortOption.SLOWEST_RTF -> "Slowest (measured)"
    }

/** "Installed" filter menu choices (issue: installed/not-installed filter) - every value is a
 * genuine [HfInstalledFilter], not a hardcoded model list. */
private fun installedFilterLabel(filter: HfInstalledFilter): String =
    when (filter) {
        HfInstalledFilter.ALL -> "All models"
        HfInstalledFilter.INSTALLED_ONLY -> "Downloaded only"
        HfInstalledFilter.NOT_INSTALLED_ONLY -> "Not downloaded"
    }

/** "Runnable" filter menu labels (issue #107) - every value is a genuine [HfSupportedFilter], never
 * a hardcoded model list. Wording matches the honest badge (issue #108): "Runs now" vs "needs
 * conversion" vs "can't run here". */
private fun supportedFilterLabel(filter: HfSupportedFilter): String =
    when (filter) {
        HfSupportedFilter.ALL -> "Any"
        HfSupportedFilter.RUNNABLE -> "Android format detected"
        HfSupportedFilter.NEEDS_CONVERSION -> "Needs conversion"
        HfSupportedFilter.IMPOSSIBLE -> "Can't run here"
        HfSupportedFilter.CHECK_AFTER_IMPORT -> "Check on import"
    }

/** Format menu labels (issue #107) - each is a genuine [HfFileFormat] the file tree revealed. */
private fun formatLabel(format: HfFileFormat): String =
    when (format) {
        HfFileFormat.ONNX -> "ONNX"
        HfFileFormat.GGUF -> "GGUF"
        HfFileFormat.SAFETENSORS -> "safetensors"
        HfFileFormat.PYTORCH -> "PyTorch"
        HfFileFormat.TFLITE -> "TensorFlow Lite"
        HfFileFormat.EXECUTORCH -> "ExecuTorch"
        HfFileFormat.NEMO -> "NeMo"
        HfFileFormat.MLX -> "MLX"
        HfFileFormat.COREML -> "CoreML"
        HfFileFormat.LITERTLM -> "LiteRT-LM"
    }

/**
 * Numeric min/max bounds for the size and estimated-parameter-count filter (issue: sort+filter by
 * size/params - [HfSizeParamFilter]). Collapsed by default so the common case (no filter) doesn't
 * add four text fields to the screen; expands once tapped, or if a filter from a previous session
 * is already active. Values are entered in the same human units the rest of this screen already
 * shows (MB, M params) and converted to raw bytes/count only on Apply - see [mbTextToBytes]/
 * [mTextToParams] - so a blank field means "no bound", never a fabricated zero.
 */
@Composable
private fun SizeParamFilterRow(
    filter: HfSizeParamFilter,
    onFilterChange: (HfSizeParamFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(filter.isActive) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (filter.isActive) "Size / params filter (active) ▾" else "Size / params filter ▾")
        }
        if (!expanded) return@Column
        var minSizeMb by remember { mutableStateOf(bytesToMbText(filter.minBytes)) }
        var maxSizeMb by remember { mutableStateOf(bytesToMbText(filter.maxBytes)) }
        var minParamsM by remember { mutableStateOf(paramsToMText(filter.minParams)) }
        var maxParamsM by remember { mutableStateOf(paramsToMText(filter.maxParams)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Min size (MB)", minSizeMb, { minSizeMb = it }, Modifier.weight(1f))
            NumberField("Max size (MB)", maxSizeMb, { maxSizeMb = it }, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Min params (M)", minParamsM, { minParamsM = it }, Modifier.weight(1f))
            NumberField("Max params (M)", maxParamsM, { maxParamsM = it }, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                onFilterChange(
                    HfSizeParamFilter(
                        minBytes = mbTextToBytes(minSizeMb),
                        maxBytes = mbTextToBytes(maxSizeMb),
                        minParams = mTextToParams(minParamsM),
                        maxParams = mTextToParams(maxParamsM),
                    ),
                )
            }) { Text("Apply") }
            OutlinedButton(onClick = {
                minSizeMb = ""
                maxSizeMb = ""
                minParamsM = ""
                maxParamsM = ""
                onFilterChange(HfSizeParamFilter())
            }) { Text("Clear") }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
    )
}

/** Filters the expanded Piper section by voice name or language (issue #71) - see
 * [HfBrowseViewModel.filterPiperVoices]; the display name already carries the language, so one
 * field covers both. */
@Composable
private fun PiperVoiceSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        label = { Text("Filter by voice name or language") },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Pagination's "fetch the next page" control (issue: Browse "Load more") - a button while idle, a
 * spinner while [loading] a page is in flight, centered so it reads as a list footer rather than
 * another result row. */
@Composable
private fun LoadMoreRow(
    loading: Boolean,
    rateLimited: Boolean,
    cooldownSeconds: Long,
    onLoadMore: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        if (loading) {
            CircularProgressIndicator()
            return@Row
        }
        // During a 429 cooldown (issue #103) the button is disabled and shows the countdown - the
        // view model auto-retries when it lifts, so this never needs a tap to resume.
        if (rateLimited) {
            OutlinedButton(onClick = onLoadMore, enabled = false) {
                Text("Rate-limited by Hugging Face - retrying in ${cooldownSeconds}s…")
            }
            return@Row
        }
        OutlinedButton(onClick = onLoadMore) { Text("Load more") }
    }
}

/** The advanced-filter fields [HfBrowseViewModel.displayedResults] reads (issue #107), bundled into
 * one stable key so the results view recomputes when any of them changes but NOT on a download tick.
 * A List compares by content, so compatibility/format maps re-trigger only when their contents move. */
private fun advancedFilterKey(state: HfBrowseUiState): List<Any?> =
    listOf(
        state.compatibility,
        state.fileFormats,
        state.supportedFilter,
        state.formatFilter,
        state.minRealtimeMultiple,
        state.engineFilter,
    )

private fun bytesToMbText(bytes: Long?): String = bytes?.let { "%.0f".format(it / BYTES_PER_MB.toDouble()) } ?: ""

private fun paramsToMText(params: Long?): String = params?.let { "%.0f".format(it / PARAMS_PER_M) } ?: ""

private fun mbTextToBytes(text: String): Long? =
    text.trim().toDoubleOrNull()?.takeIf { it > 0.0 }?.let { (it * BYTES_PER_MB).roundToLong() }

private fun mTextToParams(text: String): Long? =
    text.trim().toDoubleOrNull()?.takeIf { it > 0.0 }?.let { (it * PARAMS_PER_M).roundToLong() }

/** Every retained browse/download error this session (issue #3): selectable text plus a "Copy all"
 * button so the user can paste a full report rather than only screenshotting a toast. */
@Composable
private fun ErrorLogDialog(
    errors: List<ErrorLogEntry>,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val formatter = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val fullText = remember(errors) { errors.joinToString("\n\n") { formatErrorLine(it, formatter) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy all") }
        },
        title = { Text("Recent errors") },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    errors.forEach { error ->
                        Text(formatErrorLine(error, formatter), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}

private fun formatErrorLine(
    error: ErrorLogEntry,
    formatter: DateFormat,
): String {
    val time = formatter.format(Date(error.atMs))
    return "[$time] ${error.formatted()}"
}

/** Persistent (survives an app restart - see [DownloadDiagnosticsLog]) record of Browse download
 * failures and "downloaded, but no engine claims it yet" imports, so the user can track which
 * engines are worth adding next - not just a session-only toast. */
@Composable
private fun DiagnosticsLogDialog(
    entries: List<DiagnosticsEntry>,
    failedIds: Set<String>,
    onResolve: (DiagnosticsEntry) -> Unit,
    canOpenDownloads: Boolean,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val fullText = remember(entries) { entries.joinToString("\n\n") { formatDiagnosticsLine(it, formatter) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy all") }
                OutlinedButton(onClick = onClear) { Text("Clear") }
            }
        },
        title = { Text("Download diagnostics") },
        text = { DiagnosticsLogBody(entries, formatter, failedIds, onResolve, canOpenDownloads) },
    )
}

@Composable
private fun DiagnosticsLogBody(
    entries: List<DiagnosticsEntry>,
    formatter: DateFormat,
    failedIds: Set<String>,
    onResolve: (DiagnosticsEntry) -> Unit,
    canOpenDownloads: Boolean,
) {
    if (entries.isEmpty()) {
        Text("No download issues recorded yet.", style = MaterialTheme.typography.bodySmall)
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    val visible = remember(entries, query) {
        entries.filter { it.modelId.contains(query.trim(), ignoreCase = true) || it.detail.contains(query.trim(), ignoreCase = true) }
    }
    Column(Modifier.heightIn(max = 360.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, label = { Text("Search download log") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (visible.isEmpty()) item { SupportingText("No matching download issues") }
            items(visible) { entry ->
                var showDetails by remember(entry) { mutableStateOf(false) }
                Text(entry.modelId, style = MaterialTheme.typography.titleSmall)
                val stage = if (entry.kind == DiagnosticsKind.FAILURE) "Download failed" else "Files downloaded · Engine required"
                SupportingText("$stage · ${formatter.format(Date(entry.atMs))}")
                TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide details" else "Details") }
                if (showDetails) {
                    SelectionContainer { Text(formatDiagnosticsLine(entry, formatter)) }
                    val action = when {
                        entry.kind == DiagnosticsKind.NO_ENGINE_YET -> "Open Downloaded".takeIf { canOpenDownloads }
                        entry.modelId in failedIds -> "Resume download"
                        else -> "Find model"
                    }
                    action?.let { TextButton(onClick = { onResolve(entry) }) { Text(it) } }
                }
            }
        }
    }

}

private fun formatDiagnosticsLine(
    entry: DiagnosticsEntry,
    formatter: DateFormat,
): String {
    val time = formatter.format(Date(entry.atMs))
    val kind = if (entry.kind == DiagnosticsKind.FAILURE) "FAILED" else "downloaded, $NO_ENGINE_YET_LABEL"
    return "[$time] ${entry.modelId} - $kind: ${entry.detail}" + entry.technicalDetail?.let { "\n$it" }.orEmpty()
}

@Composable
private fun VariantPicker(
    choice: VariantChoice,
    onPick: (QuantizationVariant) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Choose model precision") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SupportingText(choice.modelId)
                choice.variants.forEach { variant ->
                    val size = remember(choice, variant) {
                        runCatching {
                            formatSize(HfSizeEstimator.estimateItems(HfQuantizedDownloadPlan.forVariant(choice.modelId, choice.files, variant)))
                        }.getOrDefault("Size unavailable")
                    }
                    TextButton(onClick = { onPick(variant) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${variant.name} · $size")
                    }
                }
            }
        },
    )
}

@Composable
private fun DownloadReviewDialog(
    review: DownloadReview,
    deviceRamBytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val downloadOnly = when (review.compatibility) {
        RunCompatibility.RUNNABLE, RunCompatibility.CHECK_AFTER_IMPORT -> false
        RunCompatibility.NEEDS_CONVERSION, RunCompatibility.IMPOSSIBLE, RunCompatibility.UNKNOWN -> true
    }
    val estimate = remember(review) { HfSizeEstimator.estimateItems(review.items) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (downloadOnly) "Download files only?" else "Review model download") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
                Text(review.modelId)
                Text("${review.items.size} files · ${formatSize(estimate)}")
                SupportingText(compatibilityLabel(review.compatibility))
                if (deviceRamBytes > 0 && !downloadOnly) {
                    SupportingText("${ByteFormat.format(deviceRamBytes)} device RAM · Runtime memory unknown")
                }
                if (downloadOnly) SupportingText("These files may require conversion or may be unusable for speech on this device.")
                if (review.freeStorageExceeded) Text("Insufficient free storage for these files.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !review.freeStorageExceeded) {
                Text(if (downloadOnly) "Download files only" else "Download")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private data class RowActions(
    val onDownload: () -> Unit,
    val onCancel: () -> Unit,
    val onLicense: () -> Unit,
)

private data class SizeState(
    val estimate: HfSizeEstimate?,
    val loading: Boolean,
    val onLoad: () -> Unit,
    val hasVariants: Boolean,
    val modelEstimate: ModelSpeedEstimate?,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendedRow(
    model: com.phonetts.core.download.builtin.BuiltInModel,
    progress: HfDownloadProgress?,
    queued: Boolean,
    localStatus: LocalModelStatus,
    actions: RowActions,
    failed: Boolean,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    Panel {
        Text(model.displayName, style = MaterialTheme.typography.titleSmall)
        SupportingText("Approx. ${model.approxSizeMb} MB download")
        model.note?.let { SupportingText(it) }
        ModelStatus(localStatus, failed, progress)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
            DownloadControl(progress != null, localStatus, actions, "Download")
            TextButton(onClick = { details = !details }) { Text(if (details) "Hide details" else "Details") }
        }
        if (details) {
            SupportingText(model.repoId)
            TextButton(onClick = actions.onLicense) { Text("Source and license") }
        }
        DownloadProgress(progress, queued)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(
    model: HfModelSummary,
    progress: HfDownloadProgress?,
    queued: Boolean,
    localStatus: LocalModelStatus,
    compatibility: RunCompatibility?,
    formats: Set<HfFileFormat>,
    reviewing: Boolean,
    canReview: Boolean,
    failed: Boolean,
    sizeState: SizeState,
    actions: RowActions,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model.id) { sizeState.onLoad() }
    val languages = remember(model) { HfLanguages.codesOf(model).distinct().map(HfLanguages::displayName) }
    Panel {
        Text(model.id.substringAfterLast('/').replace('_', ' '), style = MaterialTheme.typography.titleSmall)
        if (languages.isNotEmpty()) SupportingText(languages.take(3).joinToString(" · ") + if (languages.size > 3) " +${languages.size - 3}" else "")
        ModelStatus(localStatus, failed, progress)
        if (localStatus != LocalModelStatus.ENGINE_CONFIGURED) {
            SupportingText(if (sizeState.loading) "Checking repository…" else compatibilityLabel(compatibility))
        }
        val estimate = sizeState.estimate
        if (estimate != null) {
            SupportingText("${formatSize(estimate)} in repository" + if (sizeState.hasVariants) " · Multiple precisions" else "")
        }
        if (compatibility == RunCompatibility.RUNNABLE) {
            sizeState.modelEstimate?.let { SupportingText("${formatRealtimeMultiple(it.realtimeMultiple)}× real-time estimate") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
            val actionLabel = when {
                reviewing -> "Checking files…"
                compatibility == RunCompatibility.IMPOSSIBLE || compatibility == RunCompatibility.NEEDS_CONVERSION -> "Download files only…"
                sizeState.hasVariants -> "Choose variant"
                else -> "Review download"
            }
            DownloadControl(progress != null, localStatus, actions, actionLabel, canReview)
            TextButton(onClick = { details = !details }) { Text(if (details) "Hide details" else "Details") }
        }
        if (details) {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
                    Text(model.id, style = MaterialTheme.typography.bodyMedium)
                    if (languages.isNotEmpty()) SupportingText(languages.joinToString(", "))
                    if (formats.isNotEmpty()) SupportingText(formats.joinToString(" · ", transform = ::formatLabel))
                    SupportingText("${formatPopularity(model.downloads)} downloads · ${formatPopularity(model.likes)} likes")
                    sizeState.modelEstimate?.let { SupportingText("Approx. ${CountFormat.formatParamCount(it.paramCount)} parameters") }
                    val tags = remember(model) { (listOfNotNull(model.pipelineTag) + model.tags).distinctBy { it.lowercase() } }
                    if (tags.isNotEmpty()) SupportingText(tags.joinToString(" · "))
                }
            }
            TextButton(onClick = actions.onLicense) { Text("Source and license") }
        }
        DownloadProgress(progress, queued)
    }
}

@Composable
private fun ModelStatus(localStatus: LocalModelStatus, failed: Boolean, progress: HfDownloadProgress?) {
    if (progress != null) return
    val text = when (localStatus) {
        LocalModelStatus.ENGINE_CONFIGURED -> "Installed · Engine configured"
        LocalModelStatus.ENGINE_REQUIRED -> "Downloaded · Engine configuration required"
        LocalModelStatus.INCOMPLETE -> "Download incomplete"
        LocalModelStatus.NOT_DOWNLOADED -> if (failed) "Download failed" else null
    }
    text?.let { SupportingText(it) }
}

private fun compatibilityLabel(compatibility: RunCompatibility?): String =
    when (compatibility) {
        RunCompatibility.RUNNABLE -> "Android format detected · Engine check after download"
        RunCompatibility.NEEDS_CONVERSION -> "Conversion or a compatible export required"
        RunCompatibility.IMPOSSIBLE -> "Apple format detected · Unsupported on Android"
        RunCompatibility.CHECK_AFTER_IMPORT -> "LiteRT-LM compatibility is checked on import"
        RunCompatibility.UNKNOWN, null -> "Compatibility unknown"
    }

private fun formatPopularity(count: Int): String =
    when {
        count >= 1_000_000 -> "%.1fM".format(count / 1_000_000.0)
        count >= 1_000 -> "%.1fK".format(count / 1_000.0)
        else -> count.toString()
    }

/** A model card's Delete/Download row is followed by a progress bar when a download is in flight.
 * Shows bytes/ETA once a total size and a measured throughput are both known (issue #7) - never a
 * fabricated rate; falls back to the file-count text otherwise. */
@Composable
private fun DownloadProgress(
    progress: HfDownloadProgress?,
    queued: Boolean,
) {
    if (progress == null) return
    // Queued behind the concurrency cap (issue #101): tracked and cancellable, but not transferring
    // yet - show "Queued" instead of a 0% bar so the user sees it's waiting, not stuck.
    if (queued) {
        Text("Queued…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        return
    }
    val now = System.currentTimeMillis()
    val bytesTotal = progress.bytesTotal
    // Progress is file-count based when the plan's byte total isn't known (a repo file the tree
    // omitted a size for) - most of these repos are 1-2 large weight files, so a single-file repo
    // with no size would sit at an uninformative 0% the whole time; show it as indeterminate instead.
    if (bytesTotal == null) {
        if (progress.filesTotal <= 1) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        } else {
            LinearProgressIndicator(
                progress = { progress.filesDone.toFloat() / progress.filesTotal },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        return
    }
    Column(modifier = Modifier.padding(top = 8.dp)) {
        LinearProgressIndicator(
            progress = { (progress.bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        val etaText = progress.etaSeconds(now)?.let { " · ≈${formatDuration(it)} left" } ?: ""
        Text(
            "${ByteFormat.format(progress.bytesDone)} / ${ByteFormat.format(bytesTotal)}$etaText",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * The compact downloads subheader (issue #106) placed directly under the app bar's "Browse models"
 * title (that title is rendered by the surrounding BackScaffold, so it is not repeated here): a
 * "Downloading X models" summary line with the combined bar + "X/X GB, XX% done, X:XX left" stats
 * beneath - so download progress is glanceable up top instead of a tall bar buried below the
 * filters. Renders nothing when nothing is downloading.
 */
@Composable
private fun BrowseHeader(
    downloads: Map<String, HfDownloadProgress>,
    queuedIds: Set<String>,
) {
    if (downloads.isEmpty()) return
    val queued = downloads.keys.count { it in queuedIds }
    val suffix = if (queued > 0) " ($queued queued)" else ""
    val plural = if (downloads.size > 1) "s" else ""
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Downloading ${downloads.size} model$plural$suffix", style = MaterialTheme.typography.bodyMedium)
        DownloadsSubheader(downloads)
    }
}

/**
 * The combined download bar + stats line (issue #106): "X/X GB, XX% done, X:XX left" above a single
 * bar summing bytes across every in-flight download - including a total-download ETA from the
 * measured aggregate throughput (never a fabricated rate). Indeterminate the moment any one
 * download's total isn't known yet, rather than a fabricated percent. Renders nothing when idle.
 */
@Composable
private fun DownloadsSubheader(downloads: Map<String, HfDownloadProgress>) {
    if (downloads.isEmpty()) return
    val now = System.currentTimeMillis()
    val progresses = downloads.values.toList()
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (progresses.any { it.bytesTotal == null }) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            return@Column
        }
        val done = progresses.sumOf { it.bytesDone }
        val total = progresses.sumOf { it.bytesTotal ?: 0L }
        val percent = if (total > 0L) ((done.toDouble() / total) * PERCENT_MAX).toInt().coerceIn(0, PERCENT_MAX) else 0
        val eta = aggregateEtaText(progresses, done, total, now)
        Text(
            "${ByteFormat.format(done)} / ${ByteFormat.format(total)} · $percent% done$eta",
            style = MaterialTheme.typography.bodySmall,
        )
        val fraction = if (total > 0L) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    }
}

// Total-download ETA (issue #106): remaining bytes across every download divided by the summed
// MEASURED throughput. Empty when no download has a trustworthy rate yet (queued/just-started ones
// contribute no rate) - never a fabricated number.
private fun aggregateEtaText(
    progresses: List<HfDownloadProgress>,
    done: Long,
    total: Long,
    now: Long,
): String {
    val rate = progresses.mapNotNull { it.bytesPerSecond(now) }.sum()
    val remaining = (total - done).coerceAtLeast(0L)
    if (rate <= 0.0 || remaining <= 0L) return ""
    return " · ${formatClock(remaining / rate)} left"
}

/** The 429 cooldown notice under the search box (issue #103) - a plain caption, NOT the red error
 * banner: an expected, self-resolving wait the app auto-retries, not a user-actionable failure. */
@Composable
private fun RateLimitNotice(cooldownSeconds: Long) {
    Text(
        "Rate-limited by Hugging Face - retrying in ${cooldownSeconds}s…",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = NOT_SUPPORTED_ALPHA),
    )
}

/** Honest labeling for a prefix-only sort (issue #104): a size/param/RTF sort only reorders the
 * most-downloaded prefix already loaded, since HF is always queried by downloads and has no
 * size/RTF sort to delegate to. Shown only while that sort is active AND more pages remain. */
@Composable
private fun PrefixSortNotice(
    sort: HfSortOption,
    canLoadMore: Boolean,
    loaded: Int,
) {
    if (!canLoadMore) return
    val scope = if (sort.needsSize() || sort.needsRtf()) "Sorting applies to these results." else "Load more to expand the search."
    Text(
        "$loaded results loaded from Hugging Face. $scope",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = NOT_SUPPORTED_ALPHA),
    )
}

@Composable
private fun DownloadControl(
    isDownloading: Boolean,
    localStatus: LocalModelStatus,
    actions: RowActions,
    label: String,
    enabled: Boolean = true,
) {
    if (isDownloading) {
        TextButton(onClick = actions.onCancel) { Text("Cancel download") }
    } else if (localStatus in setOf(LocalModelStatus.NOT_DOWNLOADED, LocalModelStatus.INCOMPLETE)) {
        if (label == "Download files only…") {
            TextButton(onClick = actions.onDownload, enabled = enabled) { Text(label) }
        } else {
            Button(onClick = actions.onDownload, enabled = enabled) { Text(label) }
        }
    }
}

private fun formatSize(estimate: HfSizeEstimate): String {
    val prefix = if (estimate.isExact) "" else "≥"
    return "$prefix${ByteFormat.format(estimate.knownBytes)}"
}

private fun formatDuration(seconds: Double): String {
    val totalSeconds = seconds.roundToLong().coerceAtLeast(0L)
    if (totalSeconds < SECONDS_PER_MINUTE) return "${totalSeconds}s"
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    if (minutes < MINUTES_PER_HOUR) return "${minutes}m"
    val hours = minutes / MINUTES_PER_HOUR
    return "${hours}h ${minutes % MINUTES_PER_HOUR}m"
}

/** The aggregate download ETA (issue #106) as a clock - "M:SS" under an hour, "H:MM:SS" above - so
 * "X:XX left" reads the way a media/download timer does. */
private fun formatClock(seconds: Double): String {
    val total = seconds.roundToLong().coerceAtLeast(0L)
    val hours = total / SECONDS_PER_HOUR
    val minutes = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val secs = total % SECONDS_PER_MINUTE
    if (hours > 0L) return "%d:%02d:%02d".format(hours, minutes, secs)
    return "%d:%02d".format(minutes, secs)
}

/** Bug #5 display helper: one decimal place is plenty of precision for a heuristic estimate. */
private fun formatRealtimeMultiple(multiple: Double): String = if (multiple in 0.0..<0.05) "<0.1" else "%.1f".format(multiple)

private const val ERROR_BANNER_MAX_LINES = 3
private const val BYTES_PER_MB = 1024L * 1024L
private const val PARAMS_PER_M = 1_000_000.0
private const val SECONDS_PER_MINUTE = 60L
private const val MINUTES_PER_HOUR = 60L
private const val SECONDS_PER_HOUR = 3600L
private const val NOT_SUPPORTED_ALPHA = 0.5f
private const val PERCENT_MAX = 100
private const val RTF_SLIDER_MAX = 12f
private const val RATE_LIMIT_TICK_MS = 500L
private const val MILLIS_PER_SECOND = 1000L
