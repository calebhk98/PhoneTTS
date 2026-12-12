package com.phonetts.app.ui.pickers

import com.phonetts.core.metrics.SynthesisEvidence
import com.phonetts.core.metrics.SynthesisHistory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.metrics.BenchmarkHistory
import com.phonetts.core.metrics.ModelBenchmark

/** Searchable model control for workflows with a separate speaker selection. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPicker(
    models: List<ModelDescriptor>,
    selected: ModelDescriptor?,
    onSelect: (ModelDescriptor) -> Unit,
    modifier: Modifier = Modifier,
    /** Chooses the outlined or filled text field style. */
    outlined: Boolean = true,
    /** Optional field label. */
    label: String? = null,
    /** Text shown when nothing is selected yet. */
    placeholder: String = "Select a model",
    /**
     * Non-null enables the richer two-line row (bold model name over this summary) plus a supporting
     * line under the field and a "selected" check icon in the list. Null (Mix/Compare) keeps the
     * original bare single-line row with no extra chrome.
     */
    summary: ((ModelDescriptor) -> String)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val duplicateNames = remember(models) { repeatedModelNames(models) }
    fun modelLabel(model: ModelDescriptor): String = model.pickerName(duplicateNames)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = {
        expanded = it
        if (it) query = ""
    }, modifier = modifier) {
        val fieldModifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        if (outlined) {
            OutlinedTextField(
                value = selected?.let(::modelLabel) ?: placeholder,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = label?.let { { Text(it) } },
                supportingText = summary?.let { s -> selected?.let { { Text(s(it)) } } },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = fieldModifier,
            )
        } else {
            TextField(
                value = selected?.let(::modelLabel) ?: placeholder,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = label?.let { { Text(it) } },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = fieldModifier,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownSearch(query, { query = it }, "Search models")
            models.filter { model ->
                listOf(model.displayName, model.engineId, model.source?.repoId.orEmpty()).any { it.contains(query.trim(), ignoreCase = true) }
            }.forEach { model ->
                val isSelected = model.modelId == selected?.modelId
                DropdownMenuItem(
                    text = {
                        if (summary != null) {
                            TwoLineItem(modelLabel(model), summary(model), isSelected)
                        } else {
                            Text(modelLabel(model))
                        }
                    },
                    trailingIcon = if (summary != null) { { SelectedCheck(isSelected) } } else null,
                    onClick = {
                        onSelect(model)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * Voice picker counterpart to [ModelPicker]. Voices always come from [voices] (a descriptor's own
 * list - SSOT); [voiceLabel]'s meaning depends on [twoLine]:
 *  - [twoLine] true (main Voice card): [voiceLabel] is the SECOND line under the bold voice name
 *    (that screen passes the voice's language).
 *  - [twoLine] false (Mix/Compare): [voiceLabel] is the WHOLE row text (Mix defaults to just the
 *    name; Compare passes "name (language)").
 *
 * Favorited voices ([favoriteVoiceIds], derived from the single FavoritesStore source of truth) sort
 * first and show a filled star when both [favoriteVoiceIds] and [onToggleFavorite] are supplied; the
 * star toggle never changes the voice list itself, only its order. Callers that don't pass them
 * (Mix/Compare) get no favorites UI at all, same as before.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePicker(
    voices: List<Voice>,
    selectedVoiceId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    outlined: Boolean = true,
    label: String? = null,
    placeholder: String = "Select a voice",
    twoLine: Boolean = false,
    voiceLabel: (Voice) -> String = { it.name },
    favoriteVoiceIds: Set<String>? = null,
    onToggleFavorite: ((Voice) -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val selected = voices.firstOrNull { it.id == selectedVoiceId }
    val selectedName = selected?.name ?: placeholder
    val ordered = if (favoriteVoiceIds != null) voices.sortedByDescending { it.id in favoriteVoiceIds } else voices
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = {
        expanded = it
        if (it) query = ""
    }, modifier = modifier) {
        val fieldModifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        if (outlined) {
            OutlinedTextField(
                value = selectedName,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = label?.let { { Text(it) } },
                supportingText = if (twoLine) selected?.let { { Text(voiceLabel(it)) } } else null,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = fieldModifier,
            )
        } else {
            TextField(
                value = selectedName,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = label?.let { { Text(it) } },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = fieldModifier,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownSearch(query, { query = it }, "Search voices")
            ordered.filter { voice ->
                voice.name.contains(query.trim(), ignoreCase = true) || voice.language.contains(query.trim(), ignoreCase = true)
            }.forEach { voice ->
                val isSelected = voice.id == selectedVoiceId
                DropdownMenuItem(
                    text = {
                        if (twoLine) {
                            TwoLineItem(voice.name, voiceLabel(voice), isSelected)
                        } else {
                            Text(voiceLabel(voice))
                        }
                    },
                    trailingIcon = voiceTrailingIcon(favoriteVoiceIds, onToggleFavorite, twoLine, voice, isSelected),
                    onClick = {
                        onSelect(voice.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

// The optional trailing icon(s) for one voice row: a favorite star (when the caller wired favorites
// in) alongside a "selected" check (in two-line/richer mode), or nothing at all for the bare Mix/
// Compare rows - same three behaviors the old separate bodies had, just expressed as one guard chain.
@Composable
private fun voiceTrailingIcon(
    favoriteVoiceIds: Set<String>?,
    onToggleFavorite: ((Voice) -> Unit)?,
    twoLine: Boolean,
    voice: Voice,
    isSelected: Boolean,
): (@Composable () -> Unit)? {
    if (favoriteVoiceIds != null && onToggleFavorite != null) {
        return {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FAVORITE_ICON_SPACING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FavoriteStar(voice.id in favoriteVoiceIds) { onToggleFavorite(voice) }
                SelectedCheck(isSelected)
            }
        }
    }
    if (twoLine) return { SelectedCheck(isSelected) }
    return null
}

@Composable
private fun DropdownSearch(query: String, onQuery: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** A dropdown row rendered as a bold primary line over a muted supporting line. */
@Composable
private fun TwoLineItem(
    primary: String,
    secondary: String,
    selected: Boolean,
) {
    Column {
        Text(
            primary,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            secondary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A check icon shown only on the currently-selected dropdown row, so the pick is obvious in a long list. */
@Composable
private fun SelectedCheck(selected: Boolean) {
    if (!selected) return
    Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun FavoriteStar(
    isFavorite: Boolean,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle, modifier = Modifier.size(FAVORITE_STAR_SIZE)) {
        Icon(
            imageVector = if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
            contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
            tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val FAVORITE_STAR_SIZE = 48.dp
private val FAVORITE_ICON_SPACING = 12.dp

/** The Home voice summary. Its caller owns the sheet at the screen level. */
@Composable
fun UnifiedVoicePicker(
    selectedModel: ModelDescriptor?,
    selectedVoice: Voice?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ListItem(
        headlineContent = { Text(selectedVoice?.name ?: "Select a voice", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = selectedModel?.let { model ->
            {
                Text(
                    "${model.displayName}${selectedVoice?.let { " · ${it.language}" }.orEmpty()}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = { Icon(Icons.Filled.ChevronRight, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier.fillMaxWidth().clickable(onClickLabel = "Choose voice", onClick = onOpen),
    )
}

data class ModelPerformance(
    val rtf: Double?,
    val failed: Boolean,
    val defaultVoiceId: String = "",
    val benchmarkSuccessMillis: Long? = null,
    val benchmarkFailureMillis: Long? = null,
    val evidence: Map<String, SynthesisEvidence> = emptyMap(),
) {
    val fasterThanRealtime: Boolean get() = !failed && rtf != null && rtf.isFinite() && rtf > 0.0 && rtf < 1.0

    fun working(voiceId: String) = evidence[voiceId]?.working == true ||
        (voiceId == defaultVoiceId && benchmarkSuccessMillis != null)

    fun latestFailed(voiceId: String): Boolean {
        val observed = evidence[voiceId]
        if (observed != null && (observed.latestSuccess != null || observed.latestFailure != null)) return observed.latestFailed
        if (voiceId != defaultVoiceId) return false
        val failure = benchmarkFailureMillis ?: -1L
        val success = benchmarkSuccessMillis ?: -1L
        return failure >= 0 && failure >= success
    }

    val anyWorking: Boolean get() = (evidence.keys + defaultVoiceId).any(::working)
    val anyLatestFailure: Boolean get() = (evidence.keys + defaultVoiceId).any(::latestFailed)
    val benchmarked: Boolean get() = benchmarkSuccessMillis != null || benchmarkFailureMillis != null

    fun label(voiceId: String? = null): String {
        val voices = voiceId?.let(::listOf) ?: (evidence.keys + defaultVoiceId)
        val worked = voices.any(::working)
        val latestFailed = voices.any(::latestFailed)
        val failure = voiceId?.let { evidence[it]?.latestFailure?.failure?.label }?.let { " ($it)" }.orEmpty()
        val functional = when {
            worked && latestFailed && voiceId == null -> "Working history · Recent voice failure"
            worked && latestFailed -> "Worked before · Latest attempt failed$failure"
            worked && voiceId == null && voices.size > 1 -> "Working voices ${voices.count(::working)}/${voices.size}"
            worked -> "Working"
            latestFailed -> "Latest attempt failed$failure"
            else -> "Untested"
        }
        val benchmark = when {
            failed -> "Latest benchmark failed"
            rtf != null -> "Default voice RTF %.2f%s".format(rtf, if (fasterThanRealtime) " · Faster than real-time" else "")
            else -> "Not benchmarked"
        }
        return "$functional · $benchmark"
    }
}

internal fun BenchmarkHistory.modelPerformance(
    models: List<ModelDescriptor>,
    device: String,
    synthesis: SynthesisHistory? = null,
): Map<String, ModelPerformance> = models.associate { model ->
    val outcome = outcome(ModelBenchmark.key(model), device)
    model.modelId to ModelPerformance(
        outcome.currentRtf, outcome.failed, model.defaultVoiceId, outcome.latestSuccess?.timestampMillis,
        outcome.latestFailureMillis, model.voices.associate { it.id to (synthesis?.evidence(model, it.id) ?: SynthesisEvidence()) },
    )
}

internal fun BenchmarkHistory.hasOlderHistory(models: List<ModelDescriptor>, device: String): Boolean {
    val currentKeys = models.map(ModelBenchmark::key).toSet()
    return allKeys().any { (key, measuredDevice) -> measuredDevice == device && key !in currentKeys }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun VoicePickerSheet(
    models: List<ModelDescriptor>,
    selectedModelId: String?,
    selectedVoiceId: String?,
    favoritePairs: Set<Pair<String, String>>,
    onDismiss: () -> Unit,
    onPick: (String, String) -> Unit,
    onToggleFavorite: ((String, Voice) -> Unit)? = null,
    performance: Map<String, ModelPerformance> = emptyMap(),
    roster: Set<Pair<String, String>> = emptySet(),
    onToggleRosterVoice: ((String, String) -> Unit)? = null,
    onAddMatching: ((Set<Pair<String, String>>) -> Unit)? = null,
    hasLegacyBenchmarks: Boolean = false,
    onOpenBenchmarks: (() -> Unit)? = null,
    confirmSelection: (() -> Unit)? = null,
    benchmarkModelPicker: Boolean = false,
    preferredLanguage: String? = null,
    previewVoice: Pair<String, String>? = null,
    previewError: String? = null,
    onPreview: ((String, String) -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var fastOnly by rememberSaveable { mutableStateOf(false) }
    var statusFilter by rememberSaveable { mutableStateOf(VoiceTestFilter.ALL) }
    var showStatusFilters by remember { mutableStateOf(false) }
    var engine by rememberSaveable { mutableStateOf<String?>(null) }
    var showEngines by remember { mutableStateOf(false) }
    var matchingLanguage by rememberSaveable(preferredLanguage) { mutableStateOf(false) }
    val engines = remember(models) { models.map { it.engineId }.distinct().sorted() }
    val activeEngine = engine?.takeIf { it in engines && engines.size > 1 }
    val matches = remember(models, favoritePairs, performance, query, favoritesOnly, fastOnly, statusFilter, engine, matchingLanguage, preferredLanguage) {
        models.asSequence()
            .filter { activeEngine == null || it.engineId == activeEngine }
            .filter { !fastOnly || performance[it.modelId]?.fasterThanRealtime == true }
            .flatMap { model -> model.voices.asSequence().map { model to it } }
            .filter { (model, voice) ->
                !matchingLanguage || preferredLanguage == null || voiceLanguage(model, voice.id) in listOf(null, preferredLanguage)
            }
            .filter { (model, voice) -> statusFilter.matches(performance[model.modelId], voice.id) }
            .filter { (model, voice) -> !favoritesOnly || (model.modelId to voice.id) in favoritePairs }
            .filter { (model, voice) ->
                val needle = query.trim()
                listOfNotNull(voice.name, voice.language, model.displayName, model.engineId, model.modelId, model.source?.repoId, model.source?.variant)
                    .any { it.contains(needle, ignoreCase = true) }
            }
            .sortedWith(
                compareByDescending<Pair<ModelDescriptor, Voice>> { (model, voice) ->
                    (model.modelId to voice.id) in favoritePairs
                }.thenBy { it.first.engineId }.thenBy { it.first.displayName.lowercase() }.thenBy { it.second.name.lowercase() },
            )
            .toList()
    }
    val duplicateNames = remember(models) { repeatedModelNames(models) }
    val matchingKeys = remember(matches) { matches.map { (model, voice) -> model.modelId to voice.id }.toSet() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.heightIn(max = maxHeight)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(if (benchmarkModelPicker) "Search models" else "Search voices") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Close voice picker") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (engines.size > 1) Box {
                        FilterChip(selected = activeEngine != null, onClick = { showEngines = true }, label = { Text(activeEngine ?: "Engine") })
                        DropdownMenu(expanded = showEngines, onDismissRequest = { showEngines = false }) {
                            DropdownMenuItem(text = { Text("All engines") }, onClick = { engine = null; showEngines = false })
                            engines.forEach { id ->
                                DropdownMenuItem(text = { Text(id) }, onClick = { engine = id; showEngines = false })
                            }
                        }
                    }
                    if (preferredLanguage != null) {
                        FilterChip(selected = matchingLanguage, onClick = { matchingLanguage = !matchingLanguage },
                            label = { Text("Match $preferredLanguage or unknown") })
                    }
                    if (!benchmarkModelPicker) {
                        FilterChip(selected = favoritesOnly, onClick = { favoritesOnly = !favoritesOnly }, label = { Text("Favorites") })
                    }
                    if (performance.isNotEmpty()) {
                        FilterChip(selected = fastOnly, onClick = { fastOnly = !fastOnly }, label = { Text("RTF < 1") })
                        Box {
                            FilterChip(
                                selected = statusFilter != VoiceTestFilter.ALL,
                                onClick = { showStatusFilters = true },
                                label = { Text(if (statusFilter == VoiceTestFilter.ALL) "Test status" else statusFilter.label) },
                            )
                            DropdownMenu(expanded = showStatusFilters, onDismissRequest = { showStatusFilters = false }) {
                                VoiceTestFilter.entries.forEach { filter ->
                                    DropdownMenuItem(text = { Text(filter.label) }, onClick = {
                                        statusFilter = filter
                                        showStatusFilters = false
                                    })
                                }
                            }
                        }
                    }
                }
                if (onAddMatching != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { onAddMatching(matchingKeys) },
                            enabled = matchingKeys.any { it !in roster },
                        ) { Text(if (benchmarkModelPicker) "Select matching models" else "Select matching voices") }
                        TextButton(
                            onClick = confirmSelection ?: onDismiss,
                            enabled = confirmSelection == null || roster.isNotEmpty(),
                        ) {
                            Text(if (benchmarkModelPicker) "Run selected (${roster.size})" else "Done (${roster.size} selected)")
                        }
                    }
                }
                previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (matches.isEmpty()) {
                    val reason = when {
                        !fastOnly || performance.values.any { it.fasterThanRealtime } -> "No matching voices"
                        performance.values.none { it.rtf != null || it.failed } && hasLegacyBenchmarks ->
                            "Older benchmarks need rerunning"
                        performance.values.none { it.rtf != null || it.failed } -> "No current benchmarks"
                        performance.values.none { !it.failed && it.rtf != null } -> "Latest benchmarks failed"
                        else -> "No measured models below RTF 1"
                    }
                    Text(reason, Modifier.padding(vertical = 12.dp))
                    if (query.isNotBlank() || favoritesOnly || fastOnly || engine != null || matchingLanguage || statusFilter != VoiceTestFilter.ALL) {
                        TextButton(onClick = {
                            query = ""
                            favoritesOnly = false
                            fastOnly = false
                            engine = null
                            matchingLanguage = false
                            statusFilter = VoiceTestFilter.ALL
                        }) { Text("Clear filters") }
                    }
                    if (fastOnly && onOpenBenchmarks != null) {
                        TextButton(onClick = {
                            onDismiss()
                            onOpenBenchmarks()
                        }) { Text("Open benchmarks") }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(matches, key = { (model, voice) -> "${model.modelId.length}:${model.modelId}${voice.id}" }) { (model, voice) ->
                        val key = model.modelId to voice.id
                        val isSelected = if (onToggleRosterVoice == null) {
                            model.modelId == selectedModelId && voice.id == selectedVoiceId
                        } else {
                            key in roster
                        }
                        ListItem(
                            headlineContent = { Text(if (benchmarkModelPicker) model.pickerName(duplicateNames) else voice.name) },
                            supportingContent = {
                                val identity = if (benchmarkModelPicker) model.engineId else
                                    listOfNotNull(model.engineId, model.pickerName(duplicateNames), model.source?.variant).joinToString(" · ")
                                Text(listOfNotNull(identity, voice.language, performance[model.modelId]?.label(voice.id)).joinToString(" · "))
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SelectedCheck(isSelected)
                                    if (onPreview != null) {
                                        val previewing = previewVoice == key
                                        IconButton(onClick = { onPreview(model.modelId, voice.id) }) {
                                            Icon(
                                                if (previewing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                                if (previewing) "Stop preview" else "Preview ${voice.name}",
                                            )
                                        }
                                    }
                                    onToggleFavorite?.let { toggle ->
                                        FavoriteStar(key in favoritePairs) { toggle(model.modelId, voice) }
                                    }
                                }
                            },
                            colors = if (isSelected) {
                                ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                            } else {
                                ListItemDefaults.colors()
                            },
                            modifier = Modifier.fillMaxWidth().clickable {
                                if (onToggleRosterVoice == null) {
                                    onDismiss()
                                    onPick(model.modelId, voice.id)
                                } else {
                                    onToggleRosterVoice(model.modelId, voice.id)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

internal enum class VoiceTestFilter(val label: String) {
    ALL("All test states"), WORKING("Working"), UNTESTED("Untested"), FAILED("Latest attempt failed"),
    NOT_BENCHMARKED("Not benchmarked");

    fun matches(result: ModelPerformance?, voiceId: String? = null): Boolean {
        val working = if (voiceId == null) result?.anyWorking == true else result?.working(voiceId) == true
        val failed = if (voiceId == null) result?.anyLatestFailure == true else result?.latestFailed(voiceId) == true
        return when (this) {
            ALL -> true
            WORKING -> working
            UNTESTED -> !working && !failed
            FAILED -> failed
            NOT_BENCHMARKED -> result?.benchmarked != true
        }
    }
}

private fun repeatedModelNames(models: List<ModelDescriptor>): Set<String> =
    models.groupingBy { it.displayName }.eachCount().filterValues { it > 1 }.keys

private fun ModelDescriptor.pickerName(repeatedNames: Set<String>): String =
    if (displayName in repeatedNames) "$displayName · $modelId" else displayName


internal fun voiceLanguage(model: ModelDescriptor, voiceId: String): String? {
    val params = com.phonetts.core.engine.SynthesisParams(model.parameters.associate { it.id to it.default })
    val profile = com.phonetts.core.metrics.BenchmarkProfile.forVoice(model, voiceId, params)
    return profile.selectedLanguage?.let(com.phonetts.core.metrics.BenchmarkProfile::languageCode)
}
