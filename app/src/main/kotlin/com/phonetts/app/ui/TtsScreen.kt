package com.phonetts.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.phonetts.app.Screen
import com.phonetts.app.ui.nav.ScreenHeader
import com.phonetts.app.ui.pickers.UnifiedVoicePicker
import com.phonetts.app.ui.pickers.VoicePickerSheet
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.text.TextChunker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

private enum class ReaderPanel { AUDIO, PLAYBACK, TIMER, OUTPUT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TtsScreen(
    viewModel: TtsViewModel,
    onNavigate: (Screen) -> Unit,
    sleepTimer: SleepTimerHandle = SleepTimerHandle.None,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var panel by rememberSaveable { mutableStateOf<ReaderPanel?>(null) }
    val pickerState = rememberSaveableStateHolder()
    var showVoicePicker by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val readerSentences = remember(state.text) { TextChunker.intoSentences(state.text) }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let {
                editing = false
                viewModel.importTextFrom(it)
            }
        }
    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) { uri ->
            uri?.let { context.contentResolver.openOutputStream(it)?.let(viewModel::export) }
        }
    val sampleAllLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val tree = uri?.let { DocumentFile.fromTreeUri(context, it) } ?: return@rememberLauncherForActivityResult
            val mime = state.exportFormat.format.mimeType
            viewModel.sampleAllModels { name ->
                tree.createFile(mime, name)?.uri?.let { fileUri -> context.contentResolver.openOutputStream(fileUri) }
            }
        }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wideAndShort = maxWidth >= 480.dp && maxHeight < 400.dp
        val voiceRow: @Composable () -> Unit = {
            ReaderVoiceRow(
                state,
                onBrowse = { onNavigate(Screen.BROWSE) },
                onChooseVoice = { showVoicePicker = true },
                onAdjust = { panel = ReaderPanel.AUDIO },
            )
        }
        val header: @Composable () -> Unit = { ScreenHeader("Home") }
        val editorInsets = if (keyboardVisible) {
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
        } else Modifier
        Column(Modifier.fillMaxSize().then(editorInsets)) {
            if (!keyboardVisible) {
                if (wideAndShort) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Row(
                            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f)) { header() }
                            Box(Modifier.weight(1.5f)) { voiceRow() }
                        }
                    }
                } else {
                    header()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = PhoneTtsLayout.contentMaxWidth).fillMaxSize()) {
                    if (!keyboardVisible && !wideAndShort) voiceRow()
                    ReaderDocument(
                        state, viewModel, readerSentences, editing, { editing = it },
                        onImport = { importLauncher.launch(IMPORT_MIME_TYPES) },
                        onLibrary = { onNavigate(Screen.LIBRARY) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (state.nextText != null || (state.playbackTotalExact && !state.generating)) {
                NextTextControls(state, viewModel, keyboardVisible)
            }
            if (!keyboardVisible) {
                BottomTransportBar(
                    state, viewModel, readerSentences.size,
                    onVoice = { panel = ReaderPanel.AUDIO },
                    onPlayback = { panel = ReaderPanel.PLAYBACK },
                    onOutput = { panel = ReaderPanel.OUTPUT },
                    inlineSeek = wideAndShort,
                    sleepTimer = sleepTimer,
                    onTimer = { panel = ReaderPanel.TIMER },
                )
            }
        }
    }
    // The keyboard hides the reader controls. Keep the picker outside those controls so
    // opening the IME for a search cannot remove the dialog from composition.
    if (showVoicePicker) {
        pickerState.SaveableStateProvider("reader-voice-picker") {
            ReaderVoicePicker(state, viewModel, { onNavigate(Screen.BENCHMARK) }, onDismiss = { showVoicePicker = false })
        }
    }

    val openPanel = panel
    if (openPanel != null) {
        ModalBottomSheet(
            onDismissRequest = { panel = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = PhoneTtsLayout.margin).padding(bottom = PhoneTtsLayout.margin),
                verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
            ) {
                when (openPanel) {
                    ReaderPanel.AUDIO -> {
                        SectionHeading("Audio settings")
                        AudioSettings(state, viewModel)
                    }
                    ReaderPanel.PLAYBACK -> PlaybackCard(state, viewModel, sleepTimer)
                    ReaderPanel.TIMER -> {
                        SectionHeading("Sleep timer")
                        SleepTimerControls(sleepTimer)
                    }
                    ReaderPanel.OUTPUT -> OutputCard(
                        state, viewModel,
                        onExport = {
                            panel = null
                            exportLauncher.launch("speech.${state.exportFormat.format.fileExtension}")
                        },
                        onSampleAll = {
                            panel = null
                            sampleAllLauncher.launch(null)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderVoiceRow(
    state: TtsViewModel.UiState,
    onBrowse: () -> Unit,
    onChooseVoice: () -> Unit,
    onAdjust: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (state.models.isEmpty()) {
                TextButton(onClick = onBrowse, modifier = Modifier.padding(horizontal = PhoneTtsLayout.gap)) {
                    Text("Browse voices")
                }
            } else {
                UnifiedVoicePicker(
                    selectedModel = state.selected,
                    selectedVoice = state.voices.firstOrNull { it.id == state.voiceId },
                    onOpen = onChooseVoice,
                    modifier = Modifier.weight(1f),
                )
                val speed = formatSpeed(state.params.speed)
                TextButton(
                    onClick = onAdjust,
                    modifier = Modifier.semantics { contentDescription = "Audio settings, model speed $speed" },
                ) { Text(speed) }
            }
        }
    }
}

@Composable
private fun ReaderVoicePicker(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    onOpenBenchmarks: () -> Unit,
    onDismiss: () -> Unit,
) {
    val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
    val voiceModels = remember(state.models, state.selected?.modelId, state.blendedVoices) {
        if (state.blendedVoices.isEmpty()) {
            state.models
        } else {
            state.models.map { model ->
                if (model.modelId == state.selected?.modelId) model.copy(voices = state.voices) else model
            }
        }
    }
    DisposableEffect(viewModel) { onDispose { viewModel.stopVoicePreview() } }
    VoicePickerSheet(
        models = voiceModels,
        selectedModelId = state.selected?.modelId,
        selectedVoiceId = state.voiceId,
        favoritePairs = state.favoriteVoiceOptions.map { it.modelId to it.voiceId }.toSet(),
        onPick = viewModel::selectFavoriteVoice,
        previewVoice = state.previewVoice,
        previewError = state.previewError,
        onPreview = if (state.busy || state.playing || state.generating) null else viewModel::toggleVoicePreview,
        performance = remember(voiceModels, benchmarkRevision) { viewModel.pickerPerformance(voiceModels) },
        hasLegacyBenchmarks = remember(voiceModels, benchmarkRevision) { viewModel.hasOlderBenchmarks(voiceModels) },
        onOpenBenchmarks = onOpenBenchmarks,
        onToggleFavorite = { modelId, voice -> viewModel.toggleFavoriteVoice(modelId, voice.id) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun ReaderDocument(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    sentences: List<String>,
    editing: Boolean,
    onEdit: (Boolean) -> Unit,
    onImport: () -> Unit,
    onLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(state.text)) }
    val field = if (fieldValue.text == state.text) fieldValue else TextFieldValue(state.text)
    LaunchedEffect(editing, state.text) {
        if (!editing || fieldValue.text != state.text) fieldValue = field
    }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var confirmClear by remember(state.text) { mutableStateOf(false) }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear text?") },
            text = { Text("Unsaved text will be lost. Saved documents and your clipboard will stay intact.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    fieldValue = TextFieldValue()
                    viewModel.setText("")
                }) { Text("Clear text") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
    fun paste() {
        val text = clipboard.getText()?.text
        if (text.isNullOrEmpty()) {
            Toast.makeText(context, "No text on the clipboard", Toast.LENGTH_SHORT).show()
            return
        }
        val start = field.selection.min
        val updated = field.text.replaceRange(start, field.selection.max, text)
        fieldValue = TextFieldValue(updated, TextRange(start + text.length))
        if (updated != state.text) viewModel.editText(updated)
    }
    var more by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    val current = state.currentSentenceIndex ?: state.resumeSentenceIndex
    val savedTitle = state.libraryDocumentTitle
    val saveLabel = if (savedTitle == null) "Save to library" else "Save changes"
    val canSave = !state.savingDocument && state.text.isNotBlank() && (savedTitle == null || state.documentModified)
    val baseStyle = MaterialTheme.typography.bodyLarge
    val readingStyle = baseStyle.copy(fontSize = baseStyle.fontSize * state.readingScale, lineHeight = baseStyle.lineHeight * state.readingScale)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = PhoneTtsLayout.margin, end = PhoneTtsLayout.tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                savedTitle?.let { "$it · ${if (state.documentModified) "Modified" else "Saved"}" } ?: when {
                    state.text.isNotBlank() -> "Unsaved text"
                    editing -> "Edit text"
                    else -> "Document"
                },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.text.isEmpty()) {
                TextButton(onClick = ::paste) { Text("Paste") }
            } else {
                if (editing) {
                    IconButton(onClick = ::paste) { Icon(Icons.Filled.ContentPaste, "Paste") }
                }
                TextButton(onClick = { confirmClear = true }) { Text("Clear") }
            }
            if (editing) {
                IconButton(enabled = canSave, onClick = { viewModel.saveToLibrary() }) {
                    Icon(Icons.Filled.Save, saveLabel)
                }
            } else {
                TextButton(onClick = onImport) { Text("Import") }
            }
            IconButton(onClick = { onEdit(!editing) }) {
                Icon(if (editing) Icons.Filled.Check else Icons.Filled.Edit, if (editing) "Return to reading" else "Edit document")
            }
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, "Document actions") }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    if (editing) DropdownMenuItem(
                        text = {
                            Column {
                                Text("Read from cursor")
                                val reason = when {
                                    state.selected == null -> "Choose a voice first"
                                    state.playing -> "Stop playback first"
                                    state.text.isBlank() -> "Enter text first"
                                    else -> null
                                }
                                reason?.let { SupportingText(it) }
                            }
                        },
                        enabled = state.selected != null && !state.playing && state.text.isNotBlank(),
                        onClick = {
                            more = false
                            viewModel.playFromCursor(field.selection.start)
                            onEdit(false)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(saveLabel) },
                        enabled = canSave,
                        onClick = { more = false; viewModel.saveToLibrary() },
                    )
                    if (savedTitle != null && state.text.isNotBlank()) {
                        DropdownMenuItem(text = { Text("Save as new document") }, enabled = !state.savingDocument, onClick = {
                            more = false
                            viewModel.saveToLibrary(asNew = true)
                        })
                    }
                    if (editing) DropdownMenuItem(text = { Text("Import") }, onClick = {
                        more = false
                        onImport()
                    })
                    DropdownMenuItem(text = { Text("Library and bookmarks") }, onClick = { more = false; onLibrary() })
                }
            }
        }
        if (editing) {
            val message = if (state.savingDocument) "Saving…" else state.documentSaveMessage ?: state.status
            message?.let {
                Text(
                    it, Modifier.fillMaxWidth().padding(horizontal = PhoneTtsLayout.margin)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedTextField(
                value = field,
                onValueChange = {
                    fieldValue = it
                    if (it.text != state.text) viewModel.editText(it.text)
                },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = PhoneTtsLayout.margin)
                    .padding(bottom = PhoneTtsLayout.gap)
                    .semantics { contentDescription = "Document text" },
                placeholder = { Text("Text to speak") },
                textStyle = readingStyle,
            )
        } else {
            key(state.text) {
                DocumentReader(
                    viewModel = viewModel,
                    state = state,
                    sentences = sentences,
                    current = current,
                    follow = follow,
                    onFollowChange = { follow = it },
                    readingStyle = readingStyle,
                    onEdit = { onEdit(true) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentReader(
    viewModel: TtsViewModel,
    state: TtsViewModel.UiState,
    sentences: List<String>,
    current: Int?,
    follow: Boolean,
    onFollowChange: (Boolean) -> Unit,
    readingStyle: TextStyle,
    onEdit: () -> Unit,
    modifier: Modifier,
) {
    val ranges = remember(state.text, sentences) { TextChunker.locateSentences(state.text, sentences) }
    val blocks = remember(ranges, state.text) { readingBlocks(state.text, ranges) }
    val listState = rememberLazyListState()
    val activeBlock = remember(current, blocks) { blocks.indexOfFirst { current != null && current in it.sentences } }
    val timing = remember(current, sentences) { current?.let { sentences.getOrNull(it) }?.let(::WordTiming) }
    val word = state.sentenceFraction?.let { timing?.wordAt(it) }
    // Scroll only when the highlighted range changes, never on every clock tick.
    var locate by remember(current, word, follow) { mutableStateOf(follow && current != null) }
    if (blocks.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = PhoneTtsLayout.margin),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.toggleable(value = follow, role = Role.Switch, onValueChange = onFollowChange),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
            ) {
                Switch(checked = follow, onCheckedChange = null)
                Text("Follow speech", style = MaterialTheme.typography.labelLarge)
            }
            IconButton(enabled = activeBlock >= 0, onClick = { locate = true }) {
                Icon(Icons.Filled.MyLocation, "Find current sentence")
            }
        }
    }
    val leadingItems = listOf(state.update, state.sideloadFailureExplanation, state.documentSaveMessage, state.status).count { it != null }
    LaunchedEffect(activeBlock, locate, leadingItems) {
        if (locate && activeBlock >= 0) {
            val target = activeBlock + leadingItems
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == target }) listState.scrollToItem(target)
        }
    }
    val highlight = MaterialTheme.colorScheme.primaryContainer
    val highlightText = MaterialTheme.colorScheme.onPrimaryContainer
    val wordColor = MaterialTheme.colorScheme.primary
    val wordText = MaterialTheme.colorScheme.onPrimary
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.gap),
    ) {
        state.update?.let { update ->
            item(key = "app-update") {
                UpdateBanner(update, state.updateDownload, viewModel::downloadUpdate, viewModel::cancelUpdateDownload, viewModel::dismissUpdate)
            }
        }
        state.sideloadFailureExplanation?.let { explanation ->
            item(key = "sideload-result") { SideloadFailureBanner(explanation, viewModel::dismissSideloadFailureExplanation) }
        }
        state.documentSaveMessage?.let {
            item(key = "document-save") { SupportingText(it) }
        }
        state.status?.let {
            item(key = "reader-status") {
                SupportingText(it, Modifier.padding(bottom = PhoneTtsLayout.gap).semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (blocks.isEmpty()) {
            item(key = "empty-document") {
                SupportingText("Import a document or enter text to begin.")
                TextButton(onClick = onEdit) { Text("Enter text") }
            }
        }
        items(blocks.size, key = { "text:${blocks[it].start}" }) { blockIndex ->
            val block = blocks[blockIndex]
            val active = current?.takeIf { it in block.sentences }
            val activeWord = word.takeIf { active != null }
            val text = remember(block, active, activeWord, highlight, highlightText, wordColor, wordText) {
                buildAnnotatedString {
                    append(state.text.substring(block.start, block.end))
                    active?.let {
                        val span = ranges[it]
                        val offset = span.first - block.start
                        addStyle(SpanStyle(color = highlightText, background = highlight), offset, span.last + 1 - block.start)
                        activeWord?.let { range ->
                            addStyle(SpanStyle(color = wordText, background = wordColor), offset + range.first, offset + range.last + 1)
                        }
                    }
                }
            }
            val requester = remember { BringIntoViewRequester() }
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            LaunchedEffect(active, activeWord, layout, locate) {
                if (active != null && locate) {
                    val offset = ranges[active].first - block.start + (activeWord?.first ?: 0)
                    val line = layout?.getBoundingBox(offset) ?: return@LaunchedEffect
                    requester.bringIntoView(line)
                    locate = false
                }
            }
            SelectionContainer {
                Text(text, Modifier.bringIntoViewRequester(requester), style = readingStyle, onTextLayout = { layout = it })
            }
        }
    }
}

private data class ReadingBlock(val start: Int, val end: Int, val sentences: IntRange)

private fun readingBlocks(text: String, ranges: List<IntRange>): List<ReadingBlock> {
    if (ranges.isEmpty()) return emptyList()
    val blocks = mutableListOf<ReadingBlock>()
    var first = 0
    var start = 0
    ranges.forEachIndexed { index, range ->
        val next = ranges.getOrNull(index + 1)?.first ?: text.length
        val paragraphBreak = (range.last + 1 until next).any { text[it] == '\n' }
        if (paragraphBreak || next - start >= 280 || index == ranges.lastIndex) {
            // Text adds its own line break between items. Consume one separator at the boundary.
            val end = if (index != ranges.lastIndex && next > range.last + 1) next - 1 else next
            blocks += ReadingBlock(start, end, first..index)
            first = index + 1
            start = next
        }
    }
    return blocks
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Status and secondary playback extras. The transport itself (play/pause, prev/next/stop, the
 * sentence seek bar, and the live status line) now lives in the persistent [BottomTransportBar] docked
 * to the Scaffold, like a real media app's mini-player - it no longer scrolls away with the rest of
 * the page. Rarely-used actions (Load model, Generate, Sample voice) are folded into that bar's
 * overflow menu ([PlaybackOverflowMenu]) instead of sitting here as a wall of equal-weight buttons.
 * What's left here is the stuff that's genuinely secondary: resuming a prior stop, the "model loaded"
 * indicator, generation progress/stats, and the sleep timer.
 */
@Composable
private fun PlaybackCard(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    sleepTimer: SleepTimerHandle,
) {
    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        SectionHeading("Playback options")
        val selected = state.selected
        val isModelLoaded = selected != null && state.loadedModelId == selected.modelId

        // "Resume from where it stopped" (issue #28): shown only when a prior run left a resume point,
        // replacing the old dead-end error with a one-tap continuation from that sentence.
        if (state.resumeSentenceIndex != null && !state.playing) {
            OutlinedButton(
                onClick = viewModel::resumeFromSaved,
                enabled = selected != null && !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Resume from where it stopped") }
        }

        val speed = state.params.speed
        val estimate = remember(state.text, speed) { state.estimatedListeningSeconds }
        if (estimate > 0 && state.playbackTotalMillis <= 0) SupportingText("Estimated listening time: ${formatListeningEstimate(estimate, speed)}")
        if (state.tempoBoost) SupportingText("Playback tempo ${formatSpeed(state.tempoFactor)} · applies on next playback")

        if (isModelLoaded) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    "Model loaded",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Generation progress, labeled and SEPARATE from the playback position above (issue #123):
        // shown whenever a synthesis is running, including generating ahead during playback.
        if (state.generating || state.busy) {
            Text(
                if (state.generating) "Generating…" else state.status.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        // Measured generation stats behind a Details toggle - useful, but diagnostic, not for every glance.
        state.stats?.let { GenerationStatsView(it) }
        if (!state.busy || state.generating) state.status?.let { SupportingText(it) }

        // Sleep timer sits with the transport now (issue #123: someone using it in the dark shouldn't
        // have to scroll to the bottom of the app to find it).
        HorizontalDivider()
        SleepTimerControls(sleepTimer)
        TextButton(onClick = viewModel::stop, enabled = state.playing) { Text("Stop audio") }
    }
}

@Composable
private fun NextTextControls(state: TtsViewModel.UiState, viewModel: TtsViewModel, keyboardVisible: Boolean) {
    val next = state.nextText
    var composing by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    if (!keyboardVisible) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = PhoneTtsLayout.gap),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (next == null) {
                TextButton(onClick = { composing = true }, enabled = !state.busy) { Text("Generate next text") }
            } else {
                val label = next.failure ?: if (next.ready) "Ready" else "Generating"
                Text(
                    "$label · ${next.text.take(60)}", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = viewModel::cancelNext) { Text(if (next.ready || next.failure != null) "Remove" else "Cancel") }
                if (next.ready) {
                    TextButton(
                        enabled = !state.busy && !state.savingDocument,
                        onClick = {
                            if (state.libraryDocumentId == null || state.documentModified) switching = true
                            else viewModel.playNext()
                        },
                    ) { Text("Play next") }
                }
            }
        }
    }
    if (composing) {
        val clipboard = LocalClipboardManager.current
        val context = LocalContext.current
        var draft by remember { mutableStateOf(TextFieldValue()) }
        AlertDialog(
            onDismissRequest = { composing = false },
            title = { Text("Generate next text") },
            text = {
                Column {
                    SupportingText("Use the current voice and speed. Playback will continue until you choose Play next.")
                    OutlinedTextField(
                        value = draft, onValueChange = { draft = it }, label = { Text("Next text") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                    )
                    TextButton(onClick = {
                        val pasted = clipboard.getText()?.text
                        if (pasted.isNullOrEmpty()) {
                            Toast.makeText(context, "No text on the clipboard", Toast.LENGTH_SHORT).show()
                        } else {
                            val start = draft.selection.min
                            draft = TextFieldValue(
                                draft.text.replaceRange(start, draft.selection.max, pasted), TextRange(start + pasted.length),
                            )
                        }
                    }) { Text("Paste") }
                    if (draft.text == state.text) SupportingText("Enter a different text.")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = draft.text.isNotBlank() && draft.text != state.text && !state.busy,
                    onClick = { viewModel.generateNext(draft.text); composing = false },
                ) { Text("Generate") }
            },
            dismissButton = { TextButton(onClick = { composing = false }) { Text("Cancel") } },
        )
    }
    if (switching && next?.ready == true) {
        AlertDialog(
            onDismissRequest = { switching = false },
            title = { Text("Replace unsaved text?") },
            text = { Text("Playing the next text will replace your current draft. Save it to the library first to keep it.") },
            confirmButton = {
                TextButton(onClick = { switching = false; viewModel.playNext() }) { Text("Replace and play") }
            },
            dismissButton = { TextButton(onClick = { switching = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BottomTransportBar(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    sentenceCount: Int = remember(state.text) { TextChunker.intoSentences(state.text).size },
    onVoice: () -> Unit = {},
    onPlayback: () -> Unit = {},
    onOutput: () -> Unit = {},
    inlineSeek: Boolean = false,
    sleepTimer: SleepTimerHandle = SleepTimerHandle.None,
    onTimer: () -> Unit = {},
) {
    if (state.models.isEmpty()) return
    val speed = state.params.speed
    val listeningEstimate = remember(state.text, speed) { state.estimatedListeningSeconds }
    var dragValue by remember(state.text) { mutableStateOf<Float?>(null) }
    val lastIndex = (sentenceCount - 1).coerceAtLeast(0)
    val current = (state.currentSentenceIndex ?: state.resumeSentenceIndex ?: 0).coerceIn(0, lastIndex)
    val value = (dragValue ?: current.toFloat()).coerceIn(0f, lastIndex.toFloat())
    val seek: @Composable (Modifier) -> Unit = { modifier ->
        if (sentenceCount > 1) {
            Slider(
                value = value,
                onValueChange = { dragValue = it },
                onValueChangeFinished = {
                    dragValue?.let { viewModel.seekToSentence(it.roundToInt()) }
                    dragValue = null
                },
                valueRange = 0f..lastIndex.toFloat(),
                modifier = modifier.semantics {
                    contentDescription = "Document position"
                    stateDescription = "Text segment ${value.roundToInt() + 1} of $sentenceCount"
                },
                thumb = { Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) },
                track = { slider ->
                    val trackColor = MaterialTheme.colorScheme.outlineVariant
                    val progressColor = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                        drawRect(trackColor)
                        val width = size.width * slider.value / lastIndex
                        val origin = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                        drawRect(progressColor, topLeft = Offset(origin, 0f), size = Size(width, size.height))
                    }
                },
            )
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.widthIn(max = PhoneTtsLayout.contentMaxWidth).fillMaxWidth().padding(horizontal = PhoneTtsLayout.gap)) {
                if (!inlineSeek) seek(Modifier.fillMaxWidth())
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onPlayback, modifier = Modifier.weight(1f)) {
                        Column(Modifier.fillMaxWidth()) {
                            if (sentenceCount > 0) {
                                Text(
                                    "Text segment ${value.roundToInt() + 1} of $sentenceCount",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            SupportingText(playbackSummary(state, listeningEstimate))
                            if (state.playbackTotalMillis > 0) {
                                val elapsed = if (state.playbackPositionKnown) formatRemaining(state.playbackElapsedMillis) else "—"
                                val total = formatRemaining(state.playbackTotalMillis)
                                val approximate = if (state.playbackTotalExact) "" else "~"
                                val detail = if (state.generating && state.bufferedMillis > 0) {
                                    "${formatRemaining(state.bufferedMillis)} available"
                                } else {
                                    "listening time"
                                }
                                SupportingText("$elapsed / $approximate$total · $detail")
                            }
                        }
                    }
                    if (inlineSeek && sentenceCount > 1) {
                        seek(Modifier.weight(1.3f).padding(horizontal = PhoneTtsLayout.gap))
                    }
                    SleepTimerShortcut(sleepTimer, onTimer)
                    TransportBar(state, viewModel)
                    PlaybackOverflowMenu(state, viewModel, onVoice = onVoice, onPlayback = onPlayback, onOutput = onOutput)
                }
            }
        }
    }
}

internal fun playbackSummary(state: TtsViewModel.UiState, listeningEstimate: Double): String {
    if (state.playbackCompleted) return "Playback complete"
    if (state.playbackFailure != null) return "Playback failed"
    if (!state.playing && !state.paused) {
        return when {
            state.busy -> state.status ?: "Generating"
            state.generating -> "Generating · ${state.sentencesReady} segments ready"
            listeningEstimate > 0 -> formatListeningEstimate(listeningEstimate, state.params.speed)
            else -> formatSpeed(state.params.speed)
        }
    }

    val status = when {
        state.paused -> "Paused"
        state.status == "Loading voice…" -> "Loading voice…"
        state.buffering -> "Buffering · generating"
        state.generating && state.sentencesReady == 0 -> "Preparing audio"
        else -> "Playing"
    }
    val total = state.playbackTotalMillis.takeIf { it > 0 } ?: (listeningEstimate * MILLIS_PER_SECOND).toLong()
    if (total <= 0) return status
    val exact = state.playbackTotalExact && state.playbackTotalMillis > 0 && state.playbackPositionKnown
    val remaining = (total - state.playbackElapsedMillis).coerceAtLeast(0)
    val time = formatRemaining(if (remaining > 0) remaining.coerceAtLeast(MILLIS_PER_SECOND) else 0L)
    val left = if (exact) "$time left" else "~$time left"
    return if (status == "Playing") left else "$status · $left"
}

/**
 * The "..." menu for Load model / Generate / Sample voice (issue: button-wall) - the actions almost
 * nobody needs to reach directly, since Play already loads-and-generates-and-plays in one tap. Each
 * item keeps the exact enabled/disabled rule the old inline buttons had, so nothing reachable before
 * became unreachable - it just isn't sitting on screen at the same visual weight as Play anymore.
 */
@Composable
private fun PlaybackOverflowMenu(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    onVoice: () -> Unit,
    onPlayback: () -> Unit,
    onOutput: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = state.selected
    val isModelLoaded = selected != null && state.loadedModelId == selected.modelId
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More playback actions")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Stop audio") },
                enabled = state.playing,
                onClick = { expanded = false; viewModel.stop() },
            )
            if (state.generating) {
                DropdownMenuItem(text = { Text("Stop generating") }, onClick = { expanded = false; viewModel.stopGeneration() })
            }
            DropdownMenuItem(text = { Text("Playback options & sleep timer") }, onClick = { expanded = false; onPlayback() })
            DropdownMenuItem(
                text = { Text("Audio settings") },
                onClick = { expanded = false; onVoice() },
            )
            DropdownMenuItem(text = { Text("Audio export") }, onClick = { expanded = false; onOutput() })
            if (!isModelLoaded) {
                DropdownMenuItem(
                    text = { Text("Load model") },
                    enabled = selected != null && !state.busy && !state.playing,
                    onClick = {
                        expanded = false
                        viewModel.loadModel()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Generate without playing") },
                enabled = selected != null && !state.busy && !state.playing,
                onClick = {
                    expanded = false
                    viewModel.generateAudio()
                },
            )
            DropdownMenuItem(
                text = { Text("Sample voice") },
                enabled = selected != null && !state.busy,
                onClick = {
                    expanded = false
                    viewModel.sampleVoice()
                },
            )
        }
    }
}

// The central button's (icon, label, action) for the current state: Play when idle, Pause while
// playing, Resume while paused. One place so the button and its TalkBack label never disagree.
private fun primaryPlaybackAction(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
): Triple<androidx.compose.ui.graphics.vector.ImageVector, String, () -> Unit> =
    when {
        !state.playing -> Triple(Icons.Filled.PlayArrow, "Play", viewModel::play)
        state.paused -> Triple(Icons.Filled.PlayArrow, "Resume", viewModel::resumePlayback)
        else -> Triple(Icons.Filled.Pause, "Pause", viewModel::pausePlayback)
    }

@Composable
private fun TransportBar(state: TtsViewModel.UiState, viewModel: TtsViewModel) {
    val (playIcon, playLabel, playAction) = primaryPlaybackAction(state, viewModel)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = viewModel::skipBackSentence, enabled = state.playing) {
            Icon(Icons.Filled.SkipPrevious, "Previous sentence")
        }
        FilledIconButton(
            onClick = playAction,
            enabled = state.selected != null && (state.playing || !state.busy),
            modifier = Modifier.size(PhoneTtsLayout.touchTarget),
        ) {
            Icon(playIcon, playLabel)
        }
        IconButton(onClick = viewModel::skipForwardSentence, enabled = state.playing) {
            Icon(Icons.Filled.SkipNext, "Next sentence")
        }
    }
}

/** Export + the non-destructive post-processing toggles + the sleep timer - the "on the way out" knobs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutputCard(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
    onExport: () -> Unit,
    onSampleAll: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
        SectionHeading("Audio export")
        var confirmSampleAll by remember { mutableStateOf(false) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // "Export audio", not "Export WAV" - the format selector below can change the format, so
            // naming the button after one format contradicted it (issue #123). The chosen format still
            // shows in the picker underneath.
            OutlinedButton(
                onClick = onExport,
                enabled = state.selected != null && !state.busy,
            ) { Text("Export audio") }
            // Audition every downloaded model at once: one sample clip per model, saved to a folder.
            // Confirmed first (issue #123): with many models this loads and runs each one in turn - a
            // long, battery-heavy job - so it shouldn't fire from a single tap next to Export.
            OutlinedButton(
                onClick = { confirmSampleAll = true },
                enabled = state.models.isNotEmpty() && !state.busy && !state.playing,
            ) { Text("Sample every model") }
        }
        if (confirmSampleAll) {
            val count = state.models.size
            AlertDialog(
                onDismissRequest = { confirmSampleAll = false },
                title = { Text("Sample every model?") },
                text = {
                    Text(
                        "This loads and generates a clip for all $count installed models, one at a time. " +
                            "It can take a while and use noticeable battery.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmSampleAll = false
                        onSampleAll()
                    }) { Text("Sample all $count") }
                },
                dismissButton = { TextButton(onClick = { confirmSampleAll = false }) { Text("Cancel") } },
            )
        }
        if (viewModel.exportFormats.size > 1) {
            ExportFormatPicker(viewModel.exportFormats, state.exportFormat, viewModel::setExportFormat)
        }
        // Post-processing toggles + font size moved to Settings, and the sleep timer moved up next to
        // the transport (issue #123), so the Output card is now just export + format.
    }
}

/** Export-format picker; the list + display names come from the encoder registry (SSOT). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportFormatPicker(
    formats: List<com.phonetts.core.audio.export.AudioEncoder>,
    selected: com.phonetts.core.audio.export.AudioEncoder,
    onSelect: (com.phonetts.core.audio.export.AudioEncoder) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected.format.displayName,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Export format") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            formats.forEach { encoder ->
                DropdownMenuItem(
                    text = { Text(encoder.format.displayName) },
                    onClick = {
                        onSelect(encoder)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * Live, measured generation stats (spec: RTF is calculated, never guessed). This is diagnostic
 * detail - RTF, words/s, ETA - so it hides behind a tap rather than sitting on screen for every
 * casual listen (issue #123: it read as developer telemetry). Collapsed by default.
 */
@Composable
private fun GenerationStatsView(stats: com.phonetts.core.metrics.GenerationStats) {
    var expanded by remember { mutableStateOf(false) }
    Text(
        if (expanded) "Hide generation details" else "Generation details",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { expanded = !expanded },
    )
    if (!expanded) return
    val rtf = "%.2f".format(stats.realTimeFactor)
    val audio = "%.1f".format(stats.audioSecondsProduced)
    val eta = stats.estimatedRemainingSeconds?.let { " · ETA ${"%.0f".format(it)}s" } ?: ""
    val wps = if (stats.wordsPerSecond > 0) " · ${"%.1f".format(stats.wordsPerSecond)} words/s" else ""
    Text(
        "Generated ${audio}s of audio · ${rtf}x real-time$wps$eta",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// Offer (never force) an update: a dismissible banner that downloads the new APK IN THE APP - with
// progress and SHA-256 verification - and then offers to install it. It used to just fire the asset
// URL at the browser, whose download of GitHub's short-lived signed link would stall and never
// finish; "Open in browser" is still there as a fallback (see UpdateActions). Shown only when the
// update check found a strictly-newer release with an installable APK.
@Composable
private fun UpdateBanner(
    update: com.phonetts.core.update.UpdateStatus,
    download: com.phonetts.core.update.ApkDownloadState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Update available: ${update.latestVersion} (you have ${update.currentVersion})")
            UpdateActions(update, download, onDownload, onCancelDownload)
            OutlinedButton(onClick = onDismiss) { Text("Not now") }
        }
    }
}

// Surfaces DetectionFailureExplainer's narration of why a sideloaded folder's model couldn't be
// auto-detected (issue #19-2), with a Copy action (the LocalClipboardManager idiom BenchmarkScreen
// uses) so the owner can paste it into a bug report - this is read-only narration, it changes
// nothing and offers no retry (the user still picks a folder again via the drawer's Sideload link).
@Composable
private fun SideloadFailureBanner(
    explanation: String,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Couldn't identify that model", style = MaterialTheme.typography.titleSmall)
            Text(explanation, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(explanation)) }) { Text("Copy") }
                OutlinedButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}

@Composable
internal fun AudioSettings(state: TtsViewModel.UiState, viewModel: TtsViewModel) {
    DisposableEffect(viewModel) { onDispose { viewModel.stopVoicePreview() } }
    state.selected?.let { model ->
        if (model.parameters.isNotEmpty()) {
            SectionHeading("Voice synthesis")
            SupportingText(model.displayName)
            ParameterControls(model, state.paramValues, viewModel::setParam)
        }
        val voiceId = state.voiceId ?: model.defaultVoiceId
        TextButton(
            onClick = { viewModel.toggleVoicePreview(model.modelId, voiceId) },
            enabled = !state.busy && !state.playing && !state.generating,
        ) { Text(if (state.previewVoice != null) "Stop preview" else "Preview audio") }
        state.previewError?.let { SupportingText(it) }
    }
    AudioProcessingSettings(state, viewModel)
}

// DYNAMIC: one control per parameter the model DECLARES (descriptor.parameters - the SSOT the engine
// filled by inspecting the model). A model with no tunable parameters (e.g. CosyVoice3) renders no
// controls at all; a model that later adds an emotion selector shows a chooser here with NO change to
// this code. Nothing about "speed" is special-cased except its familiar preset shortcuts.
@Composable
private fun ParameterControls(
    descriptor: ModelDescriptor,
    paramValues: Map<String, Float>,
    onSet: (String, Float) -> Unit,
) {
    descriptor.parameters.forEach { param ->
        val value = paramValues[param.id] ?: param.default
        when (param.kind) {
            ModelParameter.Kind.CONTINUOUS -> ContinuousControl(param, value) { onSet(param.id, it) }
            ModelParameter.Kind.CHOICE -> ChoiceControl(param, value) { onSet(param.id, it) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContinuousControl(
    param: ModelParameter,
    value: Float,
    onValue: (Float) -> Unit,
) {
    val range = param.range ?: return
    Row(modifier = Modifier.fillMaxWidth()) {
        val label = if (param.id == ModelParameter.SPEED_ID) "Synthesis speed" else param.displayName
        Text(label, modifier = Modifier.weight(1f))
        Text("%.2f".format(value), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
    Slider(value = value, onValueChange = onValue, valueRange = range)
    // Speed keeps its familiar preset shortcuts; other continuous knobs just get the slider. A
    // SingleChoiceSegmentedButtonRow (M3 guidance: segmented buttons for 2-5 choices) COMPRESSES to
    // fit one line instead of wrapping to two like the FilterChip row it replaces (issue: "speed
    // adjustments... on 2 lines, looking unprofessional") - still generated from the model's own
    // declared range (SSOT), never a hardcoded control or bound.
    if (param.id != ModelParameter.SPEED_ID) return
    SupportingText("Model range ${formatSpeedPreset(range.start)}–${formatSpeedPreset(range.endInclusive)}")
    // Only presets the model's own range actually supports - clamping out-of-range presets to
    // the boundary instead would show the same value twice (e.g. two "1.50x" segments).
    val presets = SPEED_PRESETS.filter { it in range }
    if (presets.isEmpty()) return
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        presets.forEachIndexed { index, preset ->
            SegmentedButton(
                selected = kotlin.math.abs(value - preset) < PRESET_MATCH_EPSILON,
                onClick = { onValue(preset) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = presets.size),
                label = { Text(formatSpeedPreset(preset)) },
            )
        }
    }
}

// "0.75x", "1x", "1.25x", "1.5x", "2x" - trailing zeros/dot trimmed so a whole-number preset reads
// as "1x", not "1.00x", matching the short segmented-button labels this control asks for.
private fun formatSpeedPreset(preset: Float): String {
    val trimmed = "%.2f".format(preset).trimEnd('0').trimEnd('.')
    return "${trimmed}x"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceControl(
    param: ModelParameter,
    value: Float,
    onIndex: (Float) -> Unit,
) {
    val selected = value.toInt()
    Text(param.displayName)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        param.choices.forEachIndexed { index, choice ->
            FilterChip(
                selected = index == selected,
                onClick = { onIndex(index.toFloat()) },
                label = { Text(choice) },
            )
        }
    }
}

// Speed is a Float, so a preset chip is "selected" when the current value is essentially equal to it.
private const val PRESET_MATCH_EPSILON = 0.001f

private val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

// "~6 min at 1.25×" (or "~4 sec at 1.0×" under a minute) - the estimate itself (seconds) comes from
// ListeningTimeEstimator (:core, SSOT for the reading rate); this only rounds for display and formats
// the speed. Below a minute, rounding UP to "~1 min" overstated a short phrase's listening time by up
// to ~20x (issue #17) - showing seconds there instead keeps the estimate honest at that scale.
private fun formatListeningEstimate(
    seconds: Double,
    speed: Float,
): String {
    if (seconds < SECONDS_PER_MINUTE) {
        val wholeSeconds = ceil(seconds).toInt().coerceAtLeast(1)
        return "~$wholeSeconds sec at ${formatSpeed(speed)}"
    }
    val minutes = ceil(seconds / SECONDS_PER_MINUTE).toInt().coerceAtLeast(1)
    return "~$minutes min at ${formatSpeed(speed)}"
}

private fun formatSpeed(speed: Float): String {
    val trimmed = "%.2f".format(speed).trimEnd('0').trimEnd('.')
    return "${trimmed}×"
}

private val IMPORT_MIME_TYPES =
    arrayOf(
        "text/*",
        "application/pdf",
        com.phonetts.core.text.extract.DocxTextExtractor.DOCX_MIME,
    )

/**
 * Facade [MainActivity] implements over `PlaybackService.LocalBinder`'s sleep-timer calls, so
 * this UI file needs no dependency on the playback service/binder types (spec: Compose UI stays
 * a consumer, never owns service-binding lifecycle). [None] is the safe default while unbound.
 */
interface SleepTimerHandle {
    fun start(durationMillis: Long)

    fun cancel()

    fun isRunning(): Boolean

    fun remainingMillis(): Long

    companion object {
        val None =
            object : SleepTimerHandle {
                override fun start(durationMillis: Long) = Unit

                override fun cancel() = Unit

                override fun isRunning() = false

                override fun remainingMillis() = 0L
            }
    }
}

/** "Stop after N minutes" - routes to the same `stop()` a Stop tap uses (see [PlaybackService]). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepTimerControls(sleepTimer: SleepTimerHandle) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(sleepTimer) {
        while (true) {
            delay(SLEEP_TIMER_TICK_MILLIS)
            tick++
        }
    }
    // Re-executed each tick (key(tick) re-composes this block) so the remaining time stays live.
    key(tick) {
        val running = sleepTimer.isRunning()
        Text(if (running) "Sleep timer: ${formatRemaining(sleepTimer.remainingMillis())}" else "Sleep timer: off")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SLEEP_TIMER_PRESET_MINUTES.forEach { minutes ->
            OutlinedButton(onClick = { sleepTimer.start(minutes * MILLIS_PER_MINUTE) }) { Text("${minutes}m") }
        }
        OutlinedButton(onClick = sleepTimer::cancel) { Text("Off") }
    }
}

@Composable
private fun SleepTimerShortcut(sleepTimer: SleepTimerHandle, onTimer: () -> Unit) {
    if (sleepTimer === SleepTimerHandle.None) return
    var remaining by remember(sleepTimer) { mutableStateOf(sleepTimer.remainingMillis()) }
    LaunchedEffect(sleepTimer) {
        while (true) {
            remaining = sleepTimer.remainingMillis()
            delay(SLEEP_TIMER_TICK_MILLIS)
        }
    }
    TextButton(onClick = onTimer) { Text(if (remaining > 0L) "Timer ${formatRemaining(remaining)}" else "Timer") }
}

private fun formatRemaining(millis: Long): String {
    val totalSeconds = (millis / MILLIS_PER_SECOND).coerceAtLeast(0)
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return "%d:%02d".format(minutes, seconds)
}

private val SLEEP_TIMER_PRESET_MINUTES = listOf(15L, 30L, 60L)
private const val MILLIS_PER_MINUTE = 60_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SLEEP_TIMER_TICK_MILLIS = 1_000L
