package com.phonetts.app.compare

import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.PlaybackPhase
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.pickers.ModelPicker
import com.phonetts.app.ui.pickers.VoicePicker
import com.phonetts.app.ui.theme.Panel
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.model.ModelDescriptor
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
fun CompareScreen(viewModel: CompareViewModel) {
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
            ModeSelector(mode) { mode = it }
            ComparisonSample(state.text, editable = !state.busy && !state.tournament.running, viewModel::setText)

            when (mode) {
                CompareMode.AB ->
                    AbCompareSection(
                        viewModel = viewModel,
                        state = state,
                        onSaveA = { saveALauncher.launch("compare-a.wav") },
                        onSaveB = { saveBLauncher.launch("compare-b.wav") },
                    )
                CompareMode.TOURNAMENT -> TournamentSection(viewModel, state, onSaveEntry)
            }
        }
        if (mode == CompareMode.AB) ComparisonActions(viewModel, state)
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
    val canRun = !state.busy && state.text.isNotBlank() && state.a.descriptor != null && state.b.descriptor != null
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
    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        SlotCard(
            label = "A",
            models = state.models,
            selection = state.a,
            onSelectModel = viewModel::selectModelA,
            onSelectVoice = viewModel::selectVoiceA,
            playing = state.playing == CompareViewModel.Slot.A,
            operation = clipStatus(state.generation[CompareViewModel.Slot.A], state.playback[CompareViewModel.Slot.A]),
            result = state.resultA,
            locked = state.busy,
            onReplay = viewModel::replayA,
            onSave = onSaveA,
        )
        SlotCard(
            label = "B",
            models = state.models,
            selection = state.b,
            onSelectModel = viewModel::selectModelB,
            onSelectVoice = viewModel::selectVoiceB,
            playing = state.playing == CompareViewModel.Slot.B,
            operation = clipStatus(state.generation[CompareViewModel.Slot.B], state.playback[CompareViewModel.Slot.B]),
            result = state.resultB,
            locked = state.busy,
            onReplay = viewModel::replayB,
            onSave = onSaveB,
        )

        state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SlotCard(
    label: String,
    models: List<ModelDescriptor>,
    selection: CompareViewModel.Selection,
    onSelectModel: (ModelDescriptor) -> Unit,
    onSelectVoice: (String) -> Unit,
    playing: Boolean,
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
            ModelPicker(models, selection.descriptor, onSelectModel, outlined = true, label = "Model")
            VoicePicker(
                voices = selection.voices,
                selectedVoiceId = selection.voiceId,
                onSelect = onSelectVoice,
                outlined = true,
                label = "Voice",
                voiceLabel = { voice -> "${voice.name} (${voice.language})" },
            )
        }
        if (result != null) {
            val speed = if (result.synthesisSeconds > 0) result.audioSeconds / result.synthesisSeconds else null
            SupportingText(
                "%.2f s generation (incl. load) · %.2f s audio".format(result.synthesisSeconds, result.audioSeconds) +
                    (speed?.let { " · %.2f× real time".format(it) } ?: ""),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
                TextButton(onClick = onReplay, enabled = !locked && !playing) { Text("Replay $label") }
                TextButton(onClick = onSave, enabled = !locked) { Text("Export $label") }
            }
        }
    }
}

// ---- Tournament / bracket mode (issue #11) -----------------------------------------------------

@Composable
private fun TournamentSection(
    viewModel: CompareViewModel,
    state: CompareViewModel.UiState,
    onSaveEntry: (String) -> Unit,
) {
    val t = state.tournament
    val controller = viewModel.tournamentController
    val log by controller.errors.collectAsState()
    val errors = remember(log, t.operationId, t.complete) {
        if (t.complete) log.filter { it.source == "tournament" && it.operationId == t.operationId } else emptyList()
    }
    var showErrorLog by remember(t.operationId) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        Text(
            "Add several model+voice picks below, then judge them two at a time. You'll only see " +
                "\"Voice 1\" / \"Voice 2\" while judging - identities are revealed once the bracket finishes.",
            style = MaterialTheme.typography.bodySmall,
        )

        when {
            t.complete -> {
                if (t.revealedRanking.isNotEmpty()) {
                    RankingTable(
                        rows = t.revealedRanking,
                        favoriteModelIds = t.favoriteModelIds,
                        onReplay = controller::replayEntry,
                        onSave = onSaveEntry,
                        onToggleFavorite = controller::toggleFavoriteResultModel,
                    )
                }
                if (t.disqualified.isNotEmpty()) {
                    Text("Disqualified voices", style = MaterialTheme.typography.titleMedium)
                    t.disqualified.forEach { Text(it) }
                }
                if (t.flaggedReview.isNotEmpty()) {
                    FlaggedReviewSection(t.flaggedReview, onDelete = controller::deleteFlaggedModel)
                }
                Button(onClick = controller::stop) { Text("New tournament") }
            }
            t.running -> {
                ActiveMatchCard(
                    t = t,
                    onPick = controller::pickWinner,
                    onReplay = controller::replayEntry,
                    onStopAudition = controller::stopAudition,
                    onFlag = controller::flagSlot,
                )
                OutlinedButton(onClick = controller::stop) { Text("Cancel tournament") }
            }
            else -> {
                RosterBuilder(
                    models = state.models,
                    roster = t.roster,
                    onAdd = controller::addEntry,
                    onAddAll = { controller.addAllModels(state.models) },
                    onRemove = controller::removeEntry,
                )
                Button(
                    onClick = controller::start,
                    enabled = t.roster.size >= 2 && state.text.isNotBlank(),
                ) { Text("Start blind tournament (${t.roster.size} entries)") }
            }
        }

        if (errors.isNotEmpty()) {
            TextButton(onClick = { showErrorLog = true }) { Text("Errors (${errors.size})") }
        }

        if (t.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (t.running) {
            val labels = mapOf(t.slot1Id to "Voice 1", t.slot2Id to "Voice 2")
            if (t.generation.any { (id, phase) -> id !in labels && phase == InferencePhase.GENERATING }) {
                SupportingText("Generating an upcoming voice")
            }
        }
        t.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }

    if (showErrorLog) {
        TournamentErrorLogDialog(errors = errors, onDismiss = { showErrorLog = false })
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
    onAdd: (ModelDescriptor, String) -> Unit,
    onAddAll: () -> Unit,
    onRemove: (String) -> Unit,
) {
    if (models.isEmpty()) {
        Text("No models downloaded yet.")
        return
    }

    var pendingModel by remember(models) { mutableStateOf(models.first()) }
    var pendingVoice by remember(pendingModel) { mutableStateOf(pendingModel.defaultVoiceId) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(PhoneTtsLayout.cardPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Add an entry to the bracket", style = MaterialTheme.typography.titleMedium)
            ModelPicker(
                models = models,
                selected = pendingModel,
                onSelect = {
                    pendingModel = it
                    pendingVoice = it.defaultVoiceId
                },
                outlined = true,
                label = "Model",
            )
            VoicePicker(
                voices = pendingModel.voices,
                selectedVoiceId = pendingVoice,
                onSelect = { pendingVoice = it },
                outlined = true,
                label = "Voice",
                voiceLabel = { voice -> "${voice.name} (${voice.language})" },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onAdd(pendingModel, pendingVoice) }) { Text("Add to bracket") }
                // Convenience so you don't have to add every model by hand for a full-field bracket
                // (each is added with its default voice; already-added picks are skipped).
                OutlinedButton(onClick = onAddAll) { Text("Add all models") }
            }
        }
    }

    if (roster.isEmpty()) return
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
                Text(entry.label, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onRemove(entry.id) }) { Text("Remove") }
            }
        }
    }
}

@Composable
private fun ActiveMatchCard(
    t: CompareViewModel.TournamentUiState,
    onPick: (Int) -> Unit,
    onReplay: (String) -> Unit,
    onStopAudition: () -> Unit,
    onFlag: (Int) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(PhoneTtsLayout.cardPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(roundHeadline(t), style = MaterialTheme.typography.titleMedium)
            BlindSlotsRow(t, onPick, onReplay, onStopAudition, onFlag)
        }
    }
}

// "Round R - comparison (X/N)" when the within-round counter is known (issue #113b), else a plain
// "Round R - blind pick". The counter is anonymous, so showing it never breaks the blind comparison.
private fun roundHeadline(t: CompareViewModel.TournamentUiState): String {
    val round = t.roundNumber ?: 1
    val current = t.comparisonInRound
    val total = t.comparisonsInRound
    if (current == null || total == null) return "Round $round - blind pick"
    return "Round $round - comparison ($current/$total)"
}

@Composable
private fun BlindSlotsRow(
    t: CompareViewModel.TournamentUiState,
    onPick: (Int) -> Unit,
    onReplay: (String) -> Unit,
    onStopAudition: () -> Unit,
    onFlag: (Int) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BlindSlot(
            slot = 1,
            entryId = t.slot1Id,
            ready = t.slot1Ready,
            playing = t.playingSlot == 1,
            generation = t.generation[t.slot1Id],
            playback = t.playback[t.slot1Id],
            flagged = t.slot1Flagged,
            canPick = t.canPick,
            onPick = onPick,
            onReplay = onReplay,
            onStopAudition = onStopAudition,
            onFlag = onFlag,
        )
        BlindSlot(
            slot = 2,
            entryId = t.slot2Id,
            ready = t.slot2Ready,
            playing = t.playingSlot == 2,
            generation = t.generation[t.slot2Id],
            playback = t.playback[t.slot2Id],
            flagged = t.slot2Flagged,
            canPick = t.canPick,
            onPick = onPick,
            onReplay = onReplay,
            onStopAudition = onStopAudition,
            onFlag = onFlag,
        )
    }
}

// One blind slot's card: while judging, [entryId] is an OPAQUE contender id (never a label) - just
// enough for "Replay"/"Flag" to act on the already-generated audio / underlying model without
// regenerating, without revealing which model/voice it is (issues: "replay + relisten", #113d
// downvote). The flag toggle acts on the hidden model behind the slot, staying blind. There is no
// export here on purpose: saving a still-anonymous clip to a compare-entry-N.wav file mid-judging
// has no clear use and only crowded the choose/replay/flag actions - exporting lives on the final
// ranking page, once identities are revealed and the file can be named for its model.
@Composable
private fun BlindSlot(
    slot: Int,
    entryId: String?,
    ready: Boolean,
    playing: Boolean,
    generation: InferencePhase?,
    playback: PlaybackPhase?,
    flagged: Boolean,
    canPick: Boolean,
    onPick: (Int) -> Unit,
    onReplay: (String) -> Unit,
    onStopAudition: () -> Unit,
    onFlag: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val label = "Voice $slot · ${clipStatus(generation, playback) ?: "Queued"}"
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { onPick(slot) }, enabled = canPick) { Text("Choose $slot") }
        OutlinedButton(
            onClick = { if (playing) onStopAudition() else entryId?.let(onReplay) },
            enabled = ready,
        ) { Text(if (playing) "Stop $slot" else "Play $slot") }
        OutlinedButton(onClick = { onFlag(slot) }, enabled = ready) {
            Text(if (flagged) "Flagged - undo" else "Flag as bad")
        }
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

@Composable
private fun RankingTable(
    rows: List<CompareViewModel.RevealedRankRow>,
    favoriteModelIds: Set<String>,
    onReplay: (String) -> Unit,
    onSave: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.size > 1) Text("Final ranking", style = MaterialTheme.typography.titleMedium)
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
                        Text(if (rows.size == 1) row.label else "#${row.place} - ${row.label}", modifier = Modifier.weight(1f))
                        Text("RTF %.2fx".format(row.realTimeFactor))
                    }
                    Text("Judged wins: ${row.winsRecorded}", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onReplay(row.entryId) }) { Text("Replay") }
                    // "Export WAV", not "Save": this writes the clip to a .wav file via the system
                    // file picker - it is not "save as my favorite" (that's the Favorite button beside
                    // it). The old "Save" label read as favoriting and confused which button did what.
                    OutlinedButton(onClick = { onSave(row.entryId) }) { Text("Export WAV") }
                    OutlinedButton(onClick = { onToggleFavorite(row.modelId) }) {
                        Text(if (isFavorite) "Favorited" else "Favorite")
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
            "Downvoted during this tournament. Delete one to reclaim its space, or copy the list to " +
                "share/investigate.",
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
