package com.phonetts.app.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.phonetts.core.download.hf.DiagnosticsKind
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
    var showModels by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortBySize by rememberSaveable { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf(VoiceTestFilter.ALL) }
    var fastOnly by rememberSaveable { mutableStateOf(false) }
    val visibleModels = remember(state.modelStorageRows, query, sortBySize, status, fastOnly) {
        val matches = state.modelStorageRows.filter { row ->
            (row.displayName.contains(query.trim(), true) || row.modelId.contains(query.trim(), true)) &&
                (!fastOnly || row.performance?.fasterThanRealtime == true) &&
                (status == VoiceTestFilter.ALL || (row.problem == null && status.matches(row.performance)))
        }
        if (sortBySize) matches.sortedByDescending { it.sizeBytes } else matches.sortedBy { it.displayName.lowercase() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item { ListeningSection(state) }
        item {
            ModelsAndStorageSection(state)
            if (state.modelStorageRows.isNotEmpty()) {
                TextButton(onClick = { showModels = !showModels }) { Text(if (showModels) "Hide model statistics" else "Browse model statistics") }
            }
        }
        if (showModels) {
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, label = { Text("Find a model") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                TextButton(onClick = { sortBySize = !sortBySize }) { Text(if (sortBySize) "Sort by name" else "Sort by disk size") }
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
                    trailingContent = { Text(ByteFormat.format(row.sizeBytes)) },
                    modifier = MergedListItem,
                )
            }
        }
        item { BenchmarksSection(state) }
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
private fun ModelsAndStorageSection(state: StatsViewModel.UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Models & storage")
        if (state.modelCount == 0) {
            EmptyStateCard("No models downloaded yet. Add one from the model picker to see storage stats here.")
            return@Column
        }
        Card {
            Column {
                ListItem(
                    headlineContent = { Text("Downloaded models") },
                    supportingContent = { Text(formatCount(state.modelCount.toLong())) },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Storage used") },
                    supportingContent = { Text(ByteFormat.format(state.totalStorageBytes)) },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Favorites & flags") },
                    supportingContent = {
                        Text(
                            "${state.favoriteVoiceCount} favorite voices · " +
                                "${state.favoriteModelCount} favorite models · " +
                                "${state.flaggedModelCount} flagged",
                        )
                    },
                    modifier = MergedListItem,
                )

            }
        }
    }
}

private fun peakRamLabel(observedPeakRamBytes: Long?): String =
    observedPeakRamBytes?.let { "Observed process RAM ${ByteFormat.format(it)}" } ?: "Process RAM unmeasured"

// --- Benchmarks ------------------------------------------------------------------------------------

@Composable
private fun BenchmarksSection(state: StatsViewModel.UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Benchmarks")
        if (state.benchmarkTrends.isEmpty()) {
            EmptyStateCard(
                "Run Benchmarks to record model performance on this device.",
            )
            return@Column
        }
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        Card {
            Column {
                state.benchmarkTrends.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider()
                    ListItem(
                        headlineContent = { Text(row.displayName) },
                        supportingContent = {
                            val lastAttempt = if (row.latestAttemptFailed) " · Latest attempt failed" else ""
                            val date = row.latestSuccessMillis.takeIf { it > 0L }?.let { " · ${format.format(Date(it))}" }.orEmpty()
                            val profile = row.test?.let { " · ${it.profile} · ${it.voiceId}" }.orEmpty()
                            val measurement = if (row.sampleCount > 0) "${row.sampleCount} samples · ${trendLabel(row)}"
                                else "No successful measurements"
                            Text("$measurement$date$lastAttempt$profile")
                        },
                        trailingContent = { row.latestRealTimeFactor?.let { Text("RTF ${fmt2(it)}") } },
                        modifier = MergedListItem,
                    )
                }
            }
        }
    }
}

// A compact "first → latest" trend note. RTF is wall-clock per second of audio: lower is faster, so
// a decrease is an improvement (or normal warm-cache variance) and an increase reads as "slower".
// A single sample has nothing to compare against, so it just states the one measurement.
private fun trendLabel(row: BenchmarkTrendRow): String {
    val latest = row.latestRealTimeFactor ?: return "Throughput unavailable"
    if (latest <= 0.0 || !latest.isFinite()) return "Throughput unavailable"
    val throughput = "${fmt2(1.0 / latest)}× real-time throughput"
    val first = row.firstRealTimeFactor ?: return throughput
    if (row.sampleCount <= 1 || first <= 0.0 || !first.isFinite()) return throughput
    val change = ((first / latest - 1.0) * 100.0).roundToInt()
    return when {
        change > 0 -> "$throughput · $change% above first"
        change < 0 -> "$throughput · ${-change}% below first"
        else -> "$throughput · steady since first"
    }
}

// --- Downloads -------------------------------------------------------------------------------------

@Composable
private fun DownloadsSection(state: StatsViewModel.UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Downloads")
        val health = state.downloadHealth
        if (health.failureCount == 0 && health.noEngineYetCount == 0) {
            EmptyStateCard("No download issues recorded - every download so far has completed cleanly.")
            return@Column
        }
        Card {
            Column {
                ListItem(
                    headlineContent = { Text("Failed downloads") },
                    supportingContent = { Text(formatCount(health.failureCount.toLong())) },
                    modifier = MergedListItem,
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Downloaded, no engine yet") },
                    supportingContent = { Text(formatCount(health.noEngineYetCount.toLong())) },
                    modifier = MergedListItem,
                )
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
        trailingContent = { Text(kindLabel(entry.kind)) },
        modifier = MergedListItem,
    )
}

private fun formatTimestamp(atMs: Long): String = DateFormat.getDateTimeInstance().format(Date(atMs))

private fun kindLabel(kind: DiagnosticsKind): String =
    when (kind) {
        DiagnosticsKind.FAILURE -> "Failed"
        DiagnosticsKind.NO_ENGINE_YET -> "No engine yet"
    }

// --- shared helpers --------------------------------------------------------------------------------

@Composable
private fun EmptyStateCard(message: String) {
    Card {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun formatCount(value: Long): String = value.toString()

private fun fmt2(value: Double): String = "%.2f".format(value)

private fun formatDuration(totalMillis: Long): String {
    val totalSeconds = totalMillis / MILLIS_PER_SECOND
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
