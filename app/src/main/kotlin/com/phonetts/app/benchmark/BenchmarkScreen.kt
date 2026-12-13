package com.phonetts.app.benchmark

import com.phonetts.app.ui.InventorySearch
import com.phonetts.app.ui.ModelFileReferenceAction
import com.phonetts.app.ui.troubleshooting
import com.phonetts.core.metrics.SynthesisFailure

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.pickers.VoicePickerSheet
import com.phonetts.core.format.ByteFormat
import com.phonetts.core.metrics.BenchmarkEta

/**
 * Compare every downloaded model's real generation speed on the same phrase, and copy the numbers
 * out (Markdown) to paste into notes or an issue. Everything is measured by [BenchmarkViewModel] via
 * the metrics seam - no guessed figures.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BenchmarkScreen(viewModel: BenchmarkViewModel) {
    val state by viewModel.state.collectAsState()
    val clipboard = LocalClipboardManager.current
    var filter by remember { mutableStateOf(ResultFilter.ALL) }
    var showModels by remember { mutableStateOf(false) }
    val catalogRevision by viewModel.catalogRevision.collectAsState()
    val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
    val models = remember(catalogRevision) { viewModel.modelsForPicker() }
    val performance = remember(models, benchmarkRevision) { viewModel.performance(models) }

    if (showModels) {
        var selected by remember { mutableStateOf(emptySet<Pair<String, String>>()) }
        VoicePickerSheet(
            models = models,
            selectedModelId = null,
            selectedVoiceId = null,
            favoritePairs = emptySet(),
            onPick = { _, _ -> },
            onDismiss = { showModels = false },
            performance = performance,
            roster = selected,
            onToggleRosterVoice = { modelId, voiceId ->
                val key = modelId to voiceId
                selected = if (key in selected) selected - key else selected + key
            },
            onAddMatching = { selected = selected + it },
            confirmSelection = {
                showModels = false
                viewModel.runSelected(selected.map { it.first }.toSet())
            },
            benchmarkModelPicker = true,
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::run, enabled = !state.running) {
                    Text(if (state.running) "Running…" else "Benchmark all")
                }
                if (state.running) {
                    OutlinedButton(onClick = viewModel::cancel, enabled = !state.stopping) {
                        Text(if (state.stopping) "Stopping…" else "Cancel")
                    }
                }
                OutlinedButton(onClick = { showModels = true }, enabled = !state.running && models.isNotEmpty()) {
                    Text("Choose models")
                }
                OutlinedButton(onClick = viewModel::benchmarkMissing, enabled = !state.running && performance.values.any { it.rtf == null && !it.failed }) {
                    Text("Benchmark untested")
                }
                if (performance.values.any { it.failed }) {
                    OutlinedButton(onClick = viewModel::retryFailures, enabled = !state.running) { Text("Retest failed models") }
                }
                OutlinedButton(
                    onClick = { clipboard.setText(AnnotatedString(viewModel.resultsAsMarkdown())) },
                    enabled = state.rows.isNotEmpty() && !state.running,
                ) { Text("Copy results") }
            }

            if (state.running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            // Issue #116: "elapsed / estimated-total, remaining left" (e.g. "4:30 / 3:00, 2:45 left").
            state.progress?.let { progress ->
                val original = BenchmarkEta.formatClock(progress.estimatedTotalSeconds)
                val elapsed = BenchmarkEta.formatClock(progress.elapsedSeconds)
                val remaining = BenchmarkEta.formatClock(progress.remainingSeconds)
                Text(if (state.running && !state.stopping) "$elapsed elapsed · ~$original originally · ~$remaining left"
                    else "$elapsed elapsed · original estimate ~$original")
            }

            TextButton(onClick = viewModel::toggleHistory) {
                Text(if (state.showHistory) "Hide speed trend" else "Speed trend")
            }
            if (state.showHistory) SpeedTrendSection(state.rows)
        }

        if (state.rows.isNotEmpty()) {
            item {
                ResultControls(
                    sort = state.sort,
                    query = state.query,
                    onSortKey = viewModel::setSortKey,
                    onToggleDirection = viewModel::toggleSortDirection,
                    onQuery = viewModel::setQuery,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ResultFilter.entries.forEach { option ->
                        FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option.label) })
                    }
                }
                if (state.query.isNotBlank() || filter != ResultFilter.ALL) {
                    TextButton(onClick = {
                        viewModel.setQuery("")
                        filter = ResultFilter.ALL
                    }) { Text("Reset filters") }
                }
            }
            val duplicateNames = state.rows.groupingBy { it.displayName }.eachCount().filterValues { it > 1 }.keys
            val visible = BenchmarkViewModel.visibleRows(state.rows, state.sort, state.query).filter(filter::matches)
            if (visible.isEmpty()) item { Text("No results match your filters.") }
            items(visible, key = { it.modelId }) { row ->
                BenchmarkResultCard(
                    row,
                    disambiguate = row.displayName in duplicateNames,
                    canRetest = !state.running,
                    onRetest = { viewModel.retest(row.modelId) },
                )
            }
        }
    }
}

// Sort/filter controls for the results table (issue #115): a name filter plus a sort-key dropdown
// and an ascending/descending toggle. Kept compact so it stays usable on a phone. All the ordering
// logic itself is the pure [BenchmarkViewModel.visibleRows]; this only reports the user's choices.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultControls(
    sort: BenchmarkViewModel.Sort,
    query: String,
    onSortKey: (BenchmarkViewModel.SortKey) -> Unit,
    onToggleDirection: () -> Unit,
    onQuery: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InventorySearch(query, onQuery, "Filter by name")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SortKeyMenu(sort.key, onSortKey)
            TextButton(onClick = onToggleDirection) {
                Text(if (sort.ascending) "Ascending" else "Descending")
            }
        }
    }
}

@Composable
private fun SortKeyMenu(
    selected: BenchmarkViewModel.SortKey,
    onSelect: (BenchmarkViewModel.SortKey) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("Sort: ${selected.label}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            BenchmarkViewModel.SortKey.values().forEach { key ->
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

@Composable
private fun SpeedTrendSection(rows: List<BenchmarkViewModel.Row>) {
    val notes = rows.mapNotNull { row -> row.regressionNote?.let { row.displayName to it } }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Speed trend vs your last benchmark on this device. A big slowdown usually means thermal " +
                "throttling on a phone with no dedicated AI chip - let it cool and try again.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (notes.isEmpty()) {
            Text("No regressions - speeds are in line with last time (or this is the first run).")
            return@Column
        }
        notes.forEach { (model, note) -> Text("$model: $note", style = MaterialTheme.typography.bodyMedium) }
    }
}

private enum class ResultFilter(val label: String) {
    ALL("All"), PASSED("Passed"), FAILED("Failed");

    fun matches(row: BenchmarkViewModel.Row) = when (this) {
        ALL -> true
        PASSED -> row.ok
        FAILED -> !row.ok
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BenchmarkResultCard(
    row: BenchmarkViewModel.Row,
    disambiguate: Boolean,
    canRetest: Boolean,
    onRetest: () -> Unit,
) {
    var details by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.displayName, style = MaterialTheme.typography.titleMedium.copy(lineBreak = LineBreak.Paragraph))
            Text(
                listOfNotNull(row.engineId.takeIf { it.isNotBlank() }, row.modelId.takeIf { disambiguate }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Paragraph),
            )
            if (row.ok) {
                val throughput = row.realTimeFactor.takeIf { it > 0.0 && it.isFinite() }?.let { " · %.2f× real-time throughput".format(1.0 / it) }
                Text("RTF ${fmt(row.realTimeFactor)}${throughput.orEmpty()}")
            } else {
                Text(row.test?.failure?.label ?: "Benchmark failed", color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { details = true }) { Text(if (row.ok) "Metrics" else "Error details") }
                TextButton(onClick = onRetest, enabled = canRetest) { Text("Retest") }
            }
        }
    }
    if (details) {
        val body = if (row.ok) {
            listOfNotNull(
                row.identity(),
                row.profileLabel(),
                "Audio duration ${fmt(row.audioSeconds)} s",
                "Generation time ${fmt(row.wallSeconds)} s",
                row.metrics?.timeToFirstAudioSeconds?.let { "Time to first audio ${fmt(it)} s" },
                row.metrics?.modelLoadSeconds?.let { "Model load ${fmt(it)} s" },
                row.metrics?.processMemoryBytes?.let { "Observed process RAM ${ByteFormat.format(it)}" },
                row.peakRamBytes?.let { "Estimated peak RAM ${ByteFormat.format(it)}" },
            ).joinToString("\n")
        } else {
            listOfNotNull(row.identity(), row.profileLabel(), row.error, row.errorDetails).joinToString("\n\n").ifBlank { "No additional error details are available." }
        }
        val shareable = if (row.ok) body else listOfNotNull(
            row.identity(), row.profileLabel(), row.test?.failure?.label, row.shareableFailure,
        ).joinToString("\n")
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text(row.displayName) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    if (!row.ok) row.test?.failure?.let { failure ->
                        Text(failure.troubleshooting())
                        if (failure in listOf(SynthesisFailure.MISSING_FILES, SynthesisFailure.COMPATIBILITY, SynthesisFailure.ARCHITECTURE)) {
                            ModelFileReferenceAction()
                        }
                    }
                    SelectionContainer { Text(body) }
                }
            },
            confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(shareable)) }) { Text("Copy") } },
        )
    }
}

private fun fmt(value: Double): String = "%.2f".format(value)
