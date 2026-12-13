package com.phonetts.app.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import com.phonetts.app.ui.InventorySheet
import androidx.compose.ui.platform.LocalConfiguration
import com.phonetts.app.ui.InventorySearch
import java.text.NumberFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phonetts.core.download.hf.DiagnosticsEntry
import com.phonetts.app.ui.pickers.VoiceTestFilter
import com.phonetts.core.format.ByteFormat
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * The read-only Stats page (issue #130): four sections - Listening, Models & storage, Benchmarks,
 * Downloads - each a [Card] of [ListItem]s rather than a long column of raw [Text] (the app-wide
 * standing complaint this screen was explicitly asked not to repeat). Every figure is read straight
 * from [StatsViewModel.state]; this file does no measuring or estimating of its own. A section with
 * nothing recorded yet says so honestly instead of showing a wall of zeros.
 */
@Composable
fun StatsScreen(viewModel: StatsViewModel) {
    val state by viewModel.state.collectAsState()
    StatsContent(state, viewModel::removeMark)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun StatsContent(state: StatsViewModel.UiState, removeMark: (InventoryMark, MarkedItem) -> Unit) {
    var mark by rememberSaveable { mutableStateOf<InventoryMark?>(null) }
    mark?.let { kind ->
        MarkedInventory(kind, state.marks[kind].orEmpty(), { mark = null }) { removeMark(kind, it) }
    }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortBySize by rememberSaveable { mutableStateOf(false) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf(VoiceTestFilter.ALL) }
    var fastOnly by rememberSaveable { mutableStateOf(false) }
    val visibleModels = remember(state.modelStorageRows, query, sortBySize, descending, status, fastOnly) {
        val matches = state.modelStorageRows.filter { row ->
            (row.displayName.contains(query.trim(), true) || row.modelId.contains(query.trim(), true)) &&
                (!fastOnly || row.performance?.fasterThanRealtime == true) &&
                (status == VoiceTestFilter.ALL || (row.problem == null && status.matches(row.performance)))
        }
        if (sortBySize) {
            val (known, unknown) = matches.partition { it.sizeBytes != null }
            (if (descending) known.sortedByDescending { it.sizeBytes } else known.sortedBy { it.sizeBytes }) + unknown
        } else {
            if (descending) matches.sortedByDescending { it.displayName.lowercase() } else matches.sortedBy { it.displayName.lowercase() }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item { ListeningSection(state) }
        item {
            ModelsAndStorageSection(state) { mark = it }
            if (state.modelStorageRows.isNotEmpty()) {
                TextButton(onClick = { showModels = !showModels }) { Text(if (showModels) "Hide model statistics" else "Browse model statistics") }
            }
        }
        if (showModels) {
            item {
                InventorySearch(query, { query = it }, "Find a model")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        FilterChip(selected = status != VoiceTestFilter.ALL, onClick = { expanded = true },
                            label = { Text(if (status == VoiceTestFilter.ALL) "Test status" else status.label) })
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            VoiceTestFilter.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                    status = option
                                    expanded = false
                                })
                            }
                        }
                    }
                    FilterChip(selected = fastOnly, onClick = { fastOnly = !fastOnly }, label = { Text("RTF < 1") })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { sortBySize = !sortBySize }) { Text(if (sortBySize) "Sort: Disk size" else "Sort: Name") }
                    TextButton(onClick = { descending = !descending }) { Text(if (descending) "Descending" else "Ascending") }
                    if (query.isNotBlank() || fastOnly || status != VoiceTestFilter.ALL) {
                        TextButton(onClick = {
                            query = ""
                            fastOnly = false
                            status = VoiceTestFilter.ALL
                        }) { Text("Reset filters") }
                    }
                }
            }
            if (visibleModels.isEmpty()) item { Text("No model statistics match this search") }
            items(visibleModels, key = { it.modelId }) { row ->
                ListItem(
                    headlineContent = { Text(row.displayName) },
                    supportingContent = {
                        Text(row.problem?.label ?: listOfNotNull(
                            row.performance?.label(), peakRamLabel(row.observedPeakRamBytes),
                        ).joinToString(" · "))
                    },
                    trailingContent = { Text(row.sizeBytes?.let(ByteFormat::format) ?: "Android-managed") },
                    modifier = MergedListItem,
                )
            }
        }
        benchmarksSection(state)
        item { DownloadsSection(state) }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

// Every [ListItem] on this screen is read-only (none are clickable) - without this, its
// headline/supporting/trailing Text each land as their own separate TalkBack stop, so a single fact
// like "Total listening time: 5h 3m" reads as two disconnected swipes instead of one (issue #141 rule
// 3, "merge composite rows"). Shared as one val since the modifier itself carries no per-row state.
private val MergedListItem: Modifier = Modifier.semantics(mergeDescendants = true) {}

// --- Listening ------------------------------------------------------------------------------------

@Composable
private fun ListeningSection(state: StatsViewModel.UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Listening")
        if (!state.hasAnyListeningData) {
            EmptyStateCard(
                "No listening data recorded yet. Generate or play back some text to start tracking " +
                    "listening time, synthesized words, and completed generations.",
            )
            return@Column
        }
        Card {
            Column {
                ListItem(
                    headlineContent = { Text("Total listening time") },
                    supportingContent = { Text(formatDuration(state.usage.totalListeningMillis)) },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Words synthesized") },
                    supportingContent = { Text(formatCount(state.usage.totalWordsSpoken)) },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Completed generations") },
                    supportingContent = { Text(formatCount(state.usage.generationCount)) },
                    modifier = MergedListItem,
                )
                if (state.topPlayedModels.isNotEmpty()) {
                    HorizontalDivider()
                    ListItem(headlineContent = { Text("Most played", fontWeight = FontWeight.Bold) })
                    val totalPlays = state.usage.playCountByModelId.values.sum().coerceAtLeast(1L)
                    state.topPlayedModels.forEach { row ->
                        ListItem(
                            headlineContent = { Text(row.displayName) },
                            supportingContent = {
                                LinearProgressIndicator(
                                    progress = { (row.playCount.toDouble() / totalPlays).toFloat().coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                            trailingContent = { Text("${formatCount(row.playCount)} plays") },
                            modifier = MergedListItem,
                        )
                    }
                }
            }
        }
    }
}

// --- Models & storage -----------------------------------------------------------------------------

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ModelsAndStorageSection(state: StatsViewModel.UiState, onMark: (InventoryMark) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Models & storage")
        Card {
            Column {
                ListItem(
                    headlineContent = { Text("Managed model files") },
                    supportingContent = {
                        Text("${formatCount(state.modelCount.toLong())} installations · ${ByteFormat.format(state.totalStorageBytes)}")
                    },
                    modifier = MergedListItem,
                )
                if (state.systemProviderCount > 0) ListItem(
                    headlineContent = { Text("Android TTS providers") },
                    supportingContent = { Text("${formatCount(state.systemProviderCount.toLong())} · Android-managed storage") },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                    val counts = listOf(state.favoriteVoiceCount, state.favoriteModelCount, state.flaggedModelCount)
                    InventoryMark.entries.forEachIndexed { index, kind ->
                        TextButton(onClick = { onMark(kind) }) { Text("${kind.label} (${formatCount(counts[index].toLong())})") }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkedInventory(
    kind: InventoryMark,
    rows: List<MarkedItem>,
    onDismiss: () -> Unit,
    onRemove: (MarkedItem) -> Unit,
) {
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val matches = rows.filter {
        listOfNotNull(it.name, it.detail, it.modelId, it.voiceId).any { field -> field.contains(query.trim(), true) }
    }
    InventorySheet(kind.label, onDismiss) {
        if (rows.isNotEmpty()) InventorySearch(query, { query = it }, "Search ${kind.label.lowercase()}")
        LazyColumn(Modifier.weight(1f, fill = false)) {
            if (matches.isEmpty()) item { Text(if (rows.isEmpty()) "No entries yet." else "No matching entries.") }
            items(matches, key = { "${it.modelId.length}:${it.modelId}${it.voiceId.orEmpty()}" }) { row ->
                Column {
                    Text(row.name, style = MaterialTheme.typography.titleSmall)
                    val identifiers = listOfNotNull(row.detail, row.modelId.takeIf { it != row.name }, row.voiceId?.takeIf { it != row.name })
                        .distinct().joinToString(" · ")
                    if (identifiers.isNotEmpty()) Text(identifiers, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onRemove(row) }) { Text(kind.removalLabel) }
                }
            }
        }
    }
}

private fun peakRamLabel(observedPeakRamBytes: Long?): String =
    observedPeakRamBytes?.let { "Observed process RAM ${ByteFormat.format(it)}" } ?: "Process RAM unmeasured"

// --- Benchmarks ------------------------------------------------------------------------------------

private fun LazyListScope.benchmarksSection(state: StatsViewModel.UiState) {
    item("benchmarks-heading") { SectionHeader("Benchmarks") }
    if (state.benchmarkTrends.isEmpty()) {
        item("benchmarks-empty") { EmptyStateCard("Run Benchmarks to record model performance on this device.") }
        return
    }
    items(state.benchmarkTrends, key = { "benchmark:${it.engineId}" }) { row ->
        val locale = LocalConfiguration.current.locales[0]
        val format = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
        ListItem(
            headlineContent = { Text(row.displayName) },
            supportingContent = {
                val lastAttempt = if (row.latestAttemptFailed) " · Latest attempt failed" else ""
                val date = row.latestSuccessMillis.takeIf { it > 0L }?.let { " · ${format.format(Date(it))}" }.orEmpty()
                val profile = row.test?.let { " · ${it.profile} · ${it.voiceId}" }.orEmpty()
                val measurement = if (row.sampleCount > 0) "${formatCount(row.sampleCount.toLong())} samples · ${trendLabel(row)}"
                    else "No successful measurements"
                Text("$measurement$date$lastAttempt$profile")
            },
            trailingContent = { row.latestRealTimeFactor?.let { Text("RTF ${fmt2(it)}") } },
            modifier = MergedListItem,
        )
    }
}

// A compact "first → latest" trend note. RTF is wall-clock per second of audio: lower is faster, so
// a decrease is an improvement (or normal warm-cache variance) and an increase reads as "slower".
// A single sample has nothing to compare against, so it just states the one measurement.
@Composable
private fun trendLabel(row: BenchmarkTrendRow): String {
    val latest = row.latestRealTimeFactor ?: return "Throughput unavailable"
    if (latest <= 0.0 || !latest.isFinite()) return "Throughput unavailable"
    val throughput = "${fmt2(1.0 / latest)}× real-time throughput"
    val first = row.firstRealTimeFactor ?: return throughput
    if (row.sampleCount <= 1 || first <= 0.0 || !first.isFinite()) return throughput
    val change = first / latest - 1.0
    val percent = NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(kotlin.math.abs(change))
    return when {
        (change * 100).roundToInt() > 0 -> "$throughput · $percent above first"
        (change * 100).roundToInt() < 0 -> "$throughput · $percent below first"
        else -> "$throughput · steady since first"
    }
}

// --- Downloads -------------------------------------------------------------------------------------

@Composable
private fun DownloadsSection(state: StatsViewModel.UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Recent download activity")
        val health = state.downloadHealth
        if (health.counts.isEmpty()) {
            EmptyStateCard("No download or import events recorded.")
            return@Column
        }
        Card {
            Column {
                health.counts.toSortedMap().forEach { (label, count) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        trailingContent = { Text(formatCount(count.toLong())) },
                        modifier = MergedListItem,
                    )
                }
                health.recent.forEach { entry ->
                    HorizontalDivider()
                    DiagnosticsRow(entry)
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsRow(entry: DiagnosticsEntry) {
    ListItem(
        headlineContent = { Text(entry.modelId) },
        supportingContent = { Text("${entry.detail} · ${formatTimestamp(entry.atMs)}") },
        trailingContent = { Text(entry.statusLabel) },
        modifier = MergedListItem,
    )
}

private fun formatTimestamp(atMs: Long): String = DateFormat.getDateTimeInstance().format(Date(atMs))

// --- shared helpers --------------------------------------------------------------------------------

@Composable
private fun EmptyStateCard(message: String) {
    Card {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun formatCount(value: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getIntegerInstance(locale) }.format(value)
}

@Composable
private fun fmt2(value: Double): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    } }.format(value)
}

@Composable
private fun formatDuration(totalMillis: Long): String {
    val totalSeconds = totalMillis / MILLIS_PER_SECOND
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return when {
        hours > 0 -> "${formatCount(hours)}h ${formatCount(minutes)}m"
        minutes > 0 -> "${formatCount(minutes)}m ${formatCount(seconds)}s"
        else -> "${formatCount(seconds)}s"
    }
}

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
