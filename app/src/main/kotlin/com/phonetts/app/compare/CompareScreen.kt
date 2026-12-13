package com.phonetts.app.compare

import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.PlaybackPhase
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.pickers.UnifiedVoicePicker
import com.phonetts.app.ui.pickers.VoicePickerSheet
import com.phonetts.app.ui.pickers.voiceLanguage
import com.phonetts.app.ui.theme.Panel
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.metrics.BenchmarkEta
import com.phonetts.core.metrics.ListeningTimeEstimator
import com.phonetts.core.metrics.WordCounter
import com.phonetts.core.store.ErrorLogEntry
import java.text.DateFormat
import java.util.Date

/** Which comparison flow the screen is showing. Purely a UI switch - both drive the same [CompareViewModel]. */
private enum class CompareMode { AB, TOURNAMENT }

/**
 * Opt-in compare screen (issue #19-6, extended by issue #11): pick a model+voice for A and B,
 * synthesize the SAME text on each through [CompareViewModel]'s one generation path, and play them
 * back-to-back with clear labels - OR switch to tournament mode, where several model+voice picks
 * are judged two at a time, blind, in a single-elimination bracket, until a ranking is revealed.
 * NOT part of the normal reading flow - reached only from the drawer (the owner's call: "an option,
 * a new screen or toggle, not default").
 */
@Composable
fun CompareScreen(
    viewModel: CompareViewModel,
    onUseVoice: ((String, String) -> Unit)? = null,
    onOpenBenchmarks: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    var mode by rememberSaveable { mutableStateOf(CompareMode.AB) }
    val context = LocalContext.current

    // Re-read the catalog every time this screen is (re)entered - the ViewModel is Activity-scoped
    // and otherwise keeps the model list it snapshotted the FIRST time Compare was ever opened, so
    // anything downloaded/discovered since was missing from the pickers and the tournament roster.
    LaunchedEffect(Unit) { viewModel.refreshModels() }

    // Save-to-file launchers (issue: "replay + save + relisten") - a SAF "Save As" picker per side,
    // same pattern TtsScreen's export launcher uses; the ViewModel/controller do the actual encode.
    val saveALauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
            uri?.let { context.contentResolver.openOutputStream(it)?.let(viewModel::saveA) }
        }
    val saveBLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
            uri?.let { context.contentResolver.openOutputStream(it)?.let(viewModel::saveB) }
        }
    // One shared launcher for tournament entries - CreateDocument only returns a Uri, so the entry
    // id it's saving is stashed here between "Save" and the picker's callback.
    var pendingSaveEntryId by remember { mutableStateOf<String?>(null) }
    val saveEntryLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
            val entryId = pendingSaveEntryId
            pendingSaveEntryId = null
            if (uri != null && entryId != null) {
                context.contentResolver.openOutputStream(uri)?.let { viewModel.tournamentController.saveEntry(entryId, it) }
            }
        }
    val onSaveEntry: (String) -> Unit = { entryId ->
        pendingSaveEntryId = entryId
        saveEntryLauncher.launch("compare-$entryId.wav")
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.gap),
            verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
        ) {
            if (!state.tournament.running) ModeSelector(mode) {
                viewModel.pickerPreview.stop()
                viewModel.stopPlayback()
                viewModel.tournamentController.stopAudition()
                mode = it
            }
            ComparisonSample(state.text, editable = !state.busy && !state.tournament.running, viewModel::setText)

            when (if (state.tournament.running) CompareMode.TOURNAMENT else mode) {
                CompareMode.AB ->
                    AbCompareSection(
                        viewModel = viewModel,
                        state = state,
                        onSaveA = { saveALauncher.launch("compare-a.wav") },
                        onSaveB = { saveBLauncher.launch("compare-b.wav") },
                    )
                CompareMode.TOURNAMENT -> TournamentSection(viewModel, state, onSaveEntry, onUseVoice, onOpenBenchmarks)
            }
        }
        if (mode == CompareMode.AB && !state.tournament.running) ComparisonActions(viewModel, state)
        else if (!state.tournament.running && !state.tournament.complete) {
            TournamentStart(state, viewModel::startTournament)
        }
    }
}

@Composable
private fun ComparisonSample(text: String, editable: Boolean, onChange: (String) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clickable(enabled = editable, onClickLabel = "Edit comparison text") { editing = true },
    ) {
        Row(
            Modifier.padding(PhoneTtsLayout.cardPadding),
            horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                SectionHeading("Sample text")
                Text(
                    text.take(240).ifBlank { "Enter text to compare" },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Icon(Icons.Filled.Edit, contentDescription = null)
        }
    }
    if (editing && editable) {
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit comparison text") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Text to compare") }, minLines = 3, maxLines = 8,
                )
            },
            confirmButton = { TextButton(onClick = { editing = false }) { Text("Done") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComparisonActions(viewModel: CompareViewModel, state: CompareViewModel.UiState) {
    val canRun = !state.busy && !state.tournament.running && state.text.isNotBlank() && state.a.descriptor != null && state.b.descriptor != null
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider()
            if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(
                Modifier.padding(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.tight),
                horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
            ) {
                Button(onClick = viewModel::runComparison, enabled = canRun) {
                    Text(if (state.busy) "Comparing…" else "Generate & compare")
                }
                if (state.busy) TextButton(onClick = viewModel::stop) { Text("Stop") }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ModeSelector(
    mode: CompareMode,
    onChange: (CompareMode) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeButton("A/B", selected = mode == CompareMode.AB) { onChange(CompareMode.AB) }
        ModeButton("Tournament", selected = mode == CompareMode.TOURNAMENT) { onChange(CompareMode.TOURNAMENT) }
    }
}

// The filled-vs-outlined styling is the only cue a sighted user gets that this is a two-way toggle,
// not a plain button - TalkBack needs the `selected` semantics spelled out explicitly (issue #141
// rule 4), since a plain Button/OutlinedButton carries no selected state on its own the way a real
// Tab/NavigationBarItem does.
@Composable
private fun ModeButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val stateModifier =
        Modifier.semantics {
            role = Role.Tab
            this.selected = selected
        }
    if (selected) {
        Button(onClick = onClick, modifier = stateModifier) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = stateModifier) { Text(label) }
    }
}

// ---- A/B mode (issue #19-6) -------------------------------------------------------------------

@Composable
private fun AbCompareSection(
    viewModel: CompareViewModel,
    state: CompareViewModel.UiState,
    onSaveA: () -> Unit,
    onSaveB: () -> Unit,
) {
    val abPickerState = rememberSaveableStateHolder()
    var pickerSlot by rememberSaveable { mutableStateOf<CompareViewModel.Slot?>(null) }
    val locked = state.busy || state.tournament.running
    val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
    val preview by viewModel.pickerPreview.state.collectAsState()
    DisposableEffect(pickerSlot, locked) {
        onDispose { viewModel.pickerPreview.stop() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        SlotCard(
            label = "A",
            models = state.models,
            selection = state.a,
            onChoose = { pickerSlot = CompareViewModel.Slot.A },
            playing = state.playing == CompareViewModel.Slot.A,
            paused = state.pausedClip == CompareViewModel.Slot.A,
            position = state.clipPositions[CompareViewModel.Slot.A] ?: 0.0,
            onSeek = { viewModel.seekClip(CompareViewModel.Slot.A, it) },
            onToggle = { viewModel.toggleClip(CompareViewModel.Slot.A) },
            operation = clipStatus(state.generation[CompareViewModel.Slot.A], state.playback[CompareViewModel.Slot.A]),
            result = state.resultA,
            locked = locked,
            onReplay = viewModel::replayA,
            onSave = onSaveA,
        )
        SlotCard(
            label = "B",
            models = state.models,
            selection = state.b,
            onChoose = { pickerSlot = CompareViewModel.Slot.B },
            playing = state.playing == CompareViewModel.Slot.B,
            paused = state.pausedClip == CompareViewModel.Slot.B,
            position = state.clipPositions[CompareViewModel.Slot.B] ?: 0.0,
            onSeek = { viewModel.seekClip(CompareViewModel.Slot.B, it) },
            onToggle = { viewModel.toggleClip(CompareViewModel.Slot.B) },
            operation = clipStatus(state.generation[CompareViewModel.Slot.B], state.playback[CompareViewModel.Slot.B]),
            result = state.resultB,
            locked = locked,
            onReplay = viewModel::replayB,
            onSave = onSaveB,
        )

        if (state.models.isNotEmpty()) {
            TextButton(onClick = viewModel::swapComparisonVoices, enabled = !locked && state.a != state.b) { Text("Swap A and B") }
        }
        if (state.text.isNotBlank() && state.a.descriptor != null && state.b.descriptor != null) {
            val listening = remember(state.text) { ListeningTimeEstimator.estimateSeconds(WordCounter.count(state.text), 1f) * 2 }
            val actualListening = if (state.resultA != null && state.resultB != null) state.resultA.audioSeconds + state.resultB.audioSeconds else null
            val generation = remember(state.a, state.b, state.text, state.resultA, state.resultB, benchmarkRevision) {
                viewModel.comparisonWorkload(state)
            }
            SupportingText(if (actualListening == null) "Listening · ~${BenchmarkEta.formatClock(listening)} for both"
                else "Listening · ${BenchmarkEta.formatClock(actualListening)} for both")
            SupportingText(when {
                generation == null -> "Generation estimate unavailable"
                generation == 0.0 -> "Generation · clips ready"
                else -> "Generation · ~${BenchmarkEta.formatClock(generation)}"
            })
        }
        state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    pickerSlot?.takeUnless { locked }?.let { slot ->
        val selection = if (slot == CompareViewModel.Slot.A) state.a else state.b
        val revision by viewModel.benchmarkRevision.collectAsState()
        abPickerState.SaveableStateProvider("compare-voice-$slot") { VoicePickerSheet(
            models = state.models,
            selectedModelId = selection.descriptor?.modelId,
            selectedVoiceId = selection.voiceId,
            favoritePairs = remember { viewModel.pickerFavorites() },
            performance = remember(state.models, revision) { viewModel.pickerPerformance(state.models) },
            onDismiss = { pickerSlot = null },
            onPick = { modelId, voiceId -> viewModel.selectComparisonVoice(slot, modelId, voiceId) },
            previewVoice = preview.voice,
            previewError = preview.error,
            onPreview = viewModel::togglePickerPreview,
        ) }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SlotCard(
    label: String,
    models: List<ModelDescriptor>,
    selection: CompareViewModel.Selection,
    onChoose: () -> Unit,
    playing: Boolean,
    paused: Boolean,
    position: Double,
    onSeek: (Double) -> Unit,
    onToggle: () -> Unit,
    operation: String?,
    result: CompareViewModel.ResultMetrics?,
    locked: Boolean,
    onReplay: () -> Unit,
    onSave: () -> Unit,
) {
    Panel {
        Text(
            operation?.let { "Voice $label · $it" } ?: "Voice $label",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (models.isEmpty()) {
            Text("No models downloaded yet.")
            return@Panel
        }
        if (locked) {
            selection.descriptor?.let { SupportingText(it.displayName) }
            selection.voices.firstOrNull { it.id == selection.voiceId }?.let { SupportingText(it.name) }
        } else {
            UnifiedVoicePicker(
                selectedModel = selection.descriptor,
                selectedVoice = selection.voices.firstOrNull { it.id == selection.voiceId },
                onOpen = onChoose,
            )
        }
        if (result != null) {
            val speed = if (result.synthesisSeconds > 0) result.audioSeconds / result.synthesisSeconds else null
            SupportingText(
                "%.2f s generation (incl. load) · %.2f s audio".format(result.synthesisSeconds, result.audioSeconds) +
                    (speed?.let { " · %.2f× real time".format(it) } ?: ""),
            )
            ClipSeek(label, position, result.audioSeconds, onSeek)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
                TextButton(onClick = onToggle) { Text(if (playing && !paused) "Pause $label" else "Play $label") }
                TextButton(onClick = onReplay) { Text("Restart $label") }
                TextButton(onClick = onSave) { Text("Export $label") }
            }
        }
    }
}

@Composable
private fun ClipSeek(label: String, position: Double, duration: Double, onSeek: (Double) -> Unit) {
    if (duration <= 0) return
    var drag by remember { mutableStateOf<Float?>(null) }
    val shown = drag ?: position.toFloat().coerceIn(0f, duration.toFloat())
    Slider(
        value = shown,
        onValueChange = { drag = it },
        onValueChangeFinished = { drag?.let { onSeek(it.toDouble()) }; drag = null },
        valueRange = 0f..duration.toFloat(),
        modifier = Modifier.semantics { contentDescription = "Seek clip $label" },
    )
    SupportingText("${BenchmarkEta.formatClock(shown.toDouble())} / ${BenchmarkEta.formatClock(duration)}")
}

// ---- Tournament / bracket mode (issue #11) -----------------------------------------------------

@Composable
private fun TournamentSection(
    viewModel: CompareViewModel,
    state: CompareViewModel.UiState,
    onSaveEntry: (String) -> Unit,
    onUseVoice: ((String, String) -> Unit)?,
    onOpenBenchmarks: (() -> Unit)?,
) {
    val t = state.tournament
    val controller = viewModel.tournamentController
    val log by controller.errors.collectAsState()
    val preview by viewModel.pickerPreview.state.collectAsState()
    val errors = remember(log, t.operationId, t.complete) {
        if (t.complete) log.filter { it.source == "tournament" && it.operationId == t.operationId } else emptyList()
    }
    val rosterPickerState = rememberSaveableStateHolder()
    var showRosterPicker by rememberSaveable { mutableStateOf(false) }
    var showErrorLog by remember(t.operationId) { mutableStateOf(false) }
    DisposableEffect(showRosterPicker, t.running) {
        onDispose { viewModel.pickerPreview.stop() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        when {
            t.complete -> {
                if (t.revealedRanking.isNotEmpty()) {
                    RankingTable(
                        rows = t.revealedRanking,
                        favoriteModelIds = t.favoriteModelIds,
                        onReplay = controller::replayEntry,
                        onSave = onSaveEntry,
                        onToggleFavorite = controller::toggleFavoriteResultModel,
                        onUseVoice = onUseVoice,
                    )
                }
                if (t.disqualified.isNotEmpty()) {
                    Text("Disqualified voices", style = MaterialTheme.typography.titleMedium)
                    t.disqualified.forEach { Text(it) }
                }
                if (t.flaggedReview.isNotEmpty()) {
                    SupportingText("Flagged entries were saved as model flags.")
                    FlaggedReviewSection(t.flaggedReview, onDelete = controller::deleteFlaggedModel)
                }
                t.originalEstimate?.let { WorkloadEstimate(it, original = true) }
                Button(onClick = controller::stop) { Text("New tournament") }
            }
            t.running -> {
                ActiveMatchCard(
                    t = t,
                    onPick = controller::pickWinner,
                    onToggleAudition = controller::toggleAudition,
                    onReplay = controller::replayEntry,
                    onSeek = controller::seekAudition,
                    onFlag = controller::flagSlot,
                )
                TournamentProgress(t)
                OutlinedButton(onClick = controller::stop) { Text("Cancel tournament") }
            }
            else -> {
                TournamentSampleLanguage(state, viewModel::selectSampleLanguage)
                RosterBuilder(
                    models = state.models,
                    roster = t.roster,
                    unavailable = state.unavailableTournamentEntries,
                    onBrowse = { showRosterPicker = true },
                    onAddAll = { controller.addAllModels(state.models) },
                    onRemove = controller::removeEntry,
                )
                if (t.roster.size >= 2) {
                    val rounds = tournamentRoundCount(t.roster.size)
                    val comparisons = t.roster.size - 1
                    val roundLabel = if (rounds == 1) "round" else "rounds"
                    val comparisonLabel = if (comparisons == 1) "comparison" else "comparisons"
                    SupportingText("$rounds $roundLabel · Up to $comparisons $comparisonLabel")
                    val estimate = remember(t.roster, state.text) { viewModel.tournamentEstimate(t.roster, state.text) }
                    estimate?.let { WorkloadEstimate(it, original = false) }
                }
            }
        }

        if (errors.isNotEmpty()) {
            TextButton(onClick = { showErrorLog = true }) { Text("Errors (${errors.size})") }
        }

        t.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }

    if (showRosterPicker && !t.running && !t.complete) {
        val modelsById = remember(state.models) { state.models.associateBy { it.modelId } }
        val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
        rosterPickerState.SaveableStateProvider("tournament-roster") { VoicePickerSheet(
            models = state.models,
            selectedModelId = null,
            selectedVoiceId = null,
            favoritePairs = remember { viewModel.pickerFavorites() },
            performance = remember(state.models, benchmarkRevision) { viewModel.pickerPerformance(state.models) },
            hasLegacyBenchmarks = remember(state.models, benchmarkRevision) { viewModel.hasOlderBenchmarks(state.models) },
            preferredLanguage = state.sampleLanguage,
            previewVoice = preview.voice,
            previewError = preview.error,
            onPreview = viewModel::togglePickerPreview,
            onOpenBenchmarks = onOpenBenchmarks,
            onDismiss = { showRosterPicker = false },
            onPick = { _, _ -> },
            roster = t.roster.map { it.descriptor.modelId to it.voiceId }.toSet(),
            onToggleRosterVoice = { modelId, voiceId -> modelsById[modelId]?.let { controller.toggleEntry(it, voiceId) } },
            onAddMatching = { pairs ->
                controller.addEntries(pairs.mapNotNull { (modelId, voiceId) -> modelsById[modelId]?.let { it to voiceId } })
            },
        ) }
    }

    if (showErrorLog) {
        TournamentErrorLogDialog(errors = errors, onDismiss = { showErrorLog = false })
    }
}

@Composable
private fun TournamentSampleLanguage(state: CompareViewModel.UiState, onPick: (String?) -> Unit) {
    val languages = remember(state.models) {
        state.models.flatMap { model -> model.voices.mapNotNull { voiceLanguage(model, it.id) } }.distinct().sorted()
    }
    if (languages.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("Sample language · ${state.sampleLanguage ?: "Unspecified"}") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Unspecified") }, onClick = { onPick(null); expanded = false })
            languages.forEach { code ->
                DropdownMenuItem(text = { Text(code) }, onClick = { onPick(code); expanded = false })
            }
        }
    }
}

@Composable
private fun TournamentStart(state: CompareViewModel.UiState, onStart: () -> Unit) {
    val count = state.tournament.roster.size
    val blocked = state.tournamentStartBlock
    val mismatches = state.tournament.roster.count {
        val language = voiceLanguage(it.descriptor, it.voiceId)
        state.sampleLanguage != null && language != null && language != state.sampleLanguage
    }
    var confirm by remember(state.sampleLanguage, state.tournament.roster) { mutableStateOf(false) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Sample language differs") },
        text = { Text("$mismatches selected voices declare a different test language. They may produce poor audio for this sample.") },
        confirmButton = { TextButton(onClick = { confirm = false; onStart() }) { Text("Start anyway") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep editing") } },
    )
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.tight)) {
            blocked?.let { SupportingText(it) }
            Button(onClick = { if (mismatches > 0) confirm = true else onStart() }, enabled = blocked == null) { Text("Start blind tournament ($count entries)") }
        }
    }
}

/** Every auto-failed tournament voice this run (issue: "auto-fail a failing voice + copyable error
 * log"): selectable text plus a "Copy all" button, mirroring Browse's `ErrorLogDialog`. */
@Composable
private fun TournamentErrorLogDialog(
    errors: List<ErrorLogEntry>,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val formatter = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val fullText = remember(errors) { errors.joinToString("\n\n") { formatTournamentErrorLine(it, formatter) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy all") }
        },
        title = { Text("Tournament errors") },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    errors.forEach { error ->
                        Text(formatTournamentErrorLine(error, formatter), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}

private fun formatTournamentErrorLine(
    error: ErrorLogEntry,
    formatter: DateFormat,
): String {
    val time = formatter.format(Date(error.atMs))
    return "[$time] ${error.formatted()}"
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun RosterBuilder(
    models: List<ModelDescriptor>,
    roster: List<CompareViewModel.TournamentEntry>,
    unavailable: Set<String>,
    onBrowse: () -> Unit,
    onAddAll: () -> Unit,
    onRemove: (String) -> Unit,
) {
    if (models.isEmpty()) {
        Text("No models downloaded yet.")
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onBrowse) { Text("Choose voices") }
            OutlinedButton(onClick = onAddAll) { Text("Add model defaults") }
        }
    }

    if (roster.isEmpty()) return
    val duplicateLabels = remember(roster) { roster.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Bracket roster (${roster.size})", style = MaterialTheme.typography.titleMedium)
        roster.forEach { entry ->
            Row(
                // mergeDescendants = true (issue #141): the bare "Remove" label says nothing about
                // WHICH entry out of context - merging the row folds the entry's own label in, so
                // TalkBack announces "<entry>, Remove" as a single node instead of two disconnected ones.
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(if (entry.label in duplicateLabels) "${entry.label} · ${entry.descriptor.modelId}" else entry.label)
                    if (entry.id in unavailable) SupportingText("Unavailable")
                }
                OutlinedButton(onClick = { onRemove(entry.id) }) { Text("Remove") }
            }
        }
    }
}

@Composable
private fun ActiveMatchCard(
    t: CompareViewModel.TournamentUiState,
    onPick: (Int) -> Unit,
    onToggleAudition: (String) -> Unit,
    onReplay: (String) -> Unit,
    onSeek: (String, Int) -> Unit,
    onFlag: (Int) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(PhoneTtsLayout.cardPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val round = t.roundNumber
            Text(
                if (round == null) "Preparing match" else "Round $round of ${t.totalRounds} · Match ${t.comparisonInRound} of ${t.comparisonsInRound}",
                style = MaterialTheme.typography.titleMedium,
            )
            listOf(1 to t.slot1Id, 2 to t.slot2Id).forEach { (slot, id) ->
                if (id != null) {
                    androidx.compose.runtime.key(slot, id) { BlindSlot(t, slot, id, onPick, onToggleAudition, onReplay, onSeek, onFlag) }
                }
            }
        }
    }
}

@Composable
private fun WorkloadEstimate(estimate: CompareViewModel.TournamentEstimate, original: Boolean) {
    val listening = BenchmarkEta.formatClock(estimate.listeningSeconds)
    val preparation = estimate.preparationSeconds?.let {
        val coverage = if (estimate.measuredEntries == estimate.entries) "" else " for ${estimate.measuredEntries}/${estimate.entries} tested entries"
        "~${BenchmarkEta.formatClock(it)} preparation$coverage"
    } ?: "Preparation time unknown"
    val prefix = if (original) "Original estimate · " else ""
    SupportingText("$prefix~$listening for full listening · $preparation")
}

@Composable
private fun TournamentProgress(t: CompareViewModel.TournamentUiState) {
    val ready = t.generation.values.count { it == InferencePhase.READY }
    val failed = t.generation.values.count { it == InferencePhase.FAILED }
    val generating = t.generation.values.count { it == InferencePhase.LOADING || it == InferencePhase.GENERATING }
    val queued = (t.roster.size - ready - failed - generating).coerceAtLeast(0)
    SupportingText("${t.completedComparisons} of up to ${t.roster.size - 1} comparisons judged")
    SupportingText("$ready of ${t.roster.size} samples ready · $generating preparing · $queued queued · $failed failed")
    LinearProgressIndicator(progress = { ready.toFloat() / t.roster.size.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlindSlot(
    t: CompareViewModel.TournamentUiState,
    slot: Int,
    id: String,
    onPick: (Int) -> Unit,
    onToggleAudition: (String) -> Unit,
    onReplay: (String) -> Unit,
    onSeek: (String, Int) -> Unit,
    onFlag: (Int) -> Unit,
) {
    val ready = t.generation[id] == InferencePhase.READY
    val playing = t.playingSlot == slot
    val paused = playing && t.auditionPaused
    val flagged = if (slot == 1) t.slot1Flagged else t.slot2Flagged
    val status = if (paused) "Paused" else clipStatus(t.generation[id], t.playback[id]) ?: "Queued"
    val last = ((t.clipChunks[id] ?: 1) - 1).coerceAtLeast(0)
    val current = (t.clipPositions[id] ?: 0).coerceIn(0, last)
    var drag by remember { mutableStateOf<Float?>(null) }
    val elapsed = t.clipElapsedSeconds[id] ?: 0.0
    val duration = t.clipDurations[id]
    Text("Voice $slot · $status", style = MaterialTheme.typography.titleSmall)
    if (ready && duration != null) {
        val timing = "%.1f / %.1f s".format(elapsed, duration)
        Text(timing, style = MaterialTheme.typography.bodySmall)
        if (last > 0) {
            Slider(
                value = drag ?: current.toFloat(),
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    drag?.let { onSeek(id, it.toInt()) }
                    drag = null
                },
                valueRange = 0f..last.toFloat(),
                modifier = Modifier.semantics {
                    contentDescription = "Voice $slot position"
                    stateDescription = timing
                },
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onToggleAudition(id) }, enabled = ready) {
            Text(when {
                paused -> "Resume $slot"
                playing -> "Pause $slot"
                else -> "Play $slot"
            })
        }
        TextButton(onClick = { onReplay(id) }, enabled = ready) { Text("Restart $slot") }
        Button(onClick = { onPick(slot) }, enabled = t.canPick) { Text("Choose $slot") }
        TextButton(onClick = { onFlag(slot) }, enabled = ready) { Text(if (flagged) "Undo entry flag" else "Flag entry") }
    }
}

private fun clipStatus(generation: InferencePhase?, playback: PlaybackPhase?): String? =
    when (playback) {
        PlaybackPhase.QUEUED -> "Queued for playback"
        PlaybackPhase.PLAYING -> "Playing"
        PlaybackPhase.COMPLETED -> "Played"
        PlaybackPhase.CANCELLED -> "Playback cancelled"
        PlaybackPhase.FAILED -> "Playback failed"
        null -> generation?.name?.lowercase()?.replaceFirstChar { it.titlecase() }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RankingTable(
    rows: List<CompareViewModel.RevealedRankRow>,
    favoriteModelIds: Set<String>,
    onReplay: (String) -> Unit,
    onSave: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onUseVoice: ((String, String) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.size > 1) Text("Bracket results · by elimination round", style = MaterialTheme.typography.titleMedium)
        rows.sortedBy { it.place }.forEach { row ->
            val isFavorite = row.modelId in favoriteModelIds
            Column {
                // mergeDescendants = true (issue #141 rule 3): place/label, RTF, and judged-wins
                // announce as one stop; the Replay/Export/Favorite buttons below stay separate.
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val label = when {
                            rows.size == 1 -> row.label
                            row.place == 1 -> "Winner · ${row.label}"
                            else -> "#${row.place} · ${row.label}"
                        }
                        Text(label, modifier = Modifier.weight(1f))
                        Text("RTF %.2f".format(row.realTimeFactor))
                    }
                    Text("Judged wins: ${row.winsRecorded}", style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onReplay(row.entryId) }) { Text("Replay") }
                    // "Export WAV", not "Save": this writes the clip to a .wav file via the system
                    // file picker - it is not "save as my favorite" (that's the Favorite button beside
                    // it). The old "Save" label read as favoriting and confused which button did what.
                    OutlinedButton(onClick = { onSave(row.entryId) }) { Text("Export WAV") }
                    OutlinedButton(onClick = { onToggleFavorite(row.modelId) }) {
                        Text(if (isFavorite) "Favorited" else "Favorite")
                    }
                    if (onUseVoice != null) {
                        TextButton(onClick = { onUseVoice(row.modelId, row.voiceId) }) { Text("Use this voice") }
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

/** Models the user downvoted during the run, surfaced once identities are revealed (issue #113d):
 * each can be deleted (through the app's normal model-delete path) or the whole list copied to a
 * shareable log to investigate later (e.g. an "English" slot that was actually a Russian model). */
@Composable
private fun FlaggedReviewSection(
    rows: List<CompareViewModel.FlaggedReviewRow>,
    onDelete: (String) -> Unit,
) {
    var showLog by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Flagged models (${rows.size})", style = MaterialTheme.typography.titleMedium)
        Text(
            "Flags are saved for review. Deleting a model removes its local files.",
            style = MaterialTheme.typography.bodySmall,
        )
        rows.forEach { row ->
            Row(
                // Same reasoning as RosterBuilder's roster row: fold the model's own label into the
                // bare "Delete" button so TalkBack says which model, not just the action (issue #141).
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.label, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onDelete(row.modelId) }) { Text("Delete") }
            }
        }
        TextButton(onClick = { showLog = true }) { Text("Copy flagged log") }
    }

    if (showLog) {
        FlaggedLogDialog(rows = rows, onDismiss = { showLog = false })
    }
}

/** Selectable text of every flagged model plus a "Copy all" button, mirroring [TournamentErrorLogDialog]
 * so the export affordance is the same familiar pattern (issue #113d "copy/export them to a log"). */
@Composable
private fun FlaggedLogDialog(
    rows: List<CompareViewModel.FlaggedReviewRow>,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val fullText = remember(rows) { rows.joinToString("\n") { "${it.label} (${it.modelId})" } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy all") }
        },
        title = { Text("Flagged models") },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rows.forEach { row ->
                        Text("${row.label} (${row.modelId})", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}
