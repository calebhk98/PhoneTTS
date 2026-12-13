package com.phonetts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** User-facing import guidance, diagnostics and links to common setup actions. */
@Composable
fun HelpScreen(
    // The durable error log's rows, newest-first, already formatted to one line each (see
    // MainActivity). Surfaced here (issue #109) so the user has a copyable "why" when a model - e.g. a
    // LiteRT .tflite - fails to load or run, or the app itself crashed (each such row is tagged
    // "[crash] ..." by MainActivity's `source` prefix, since CrashReporter records crashes under the
    // "crash" source - see com.phonetts.core.diagnostics.CrashLogFormatter).
    errorLogEntries: List<String> = emptyList(),
    // Forgets every recorded error/crash (durableErrorLog.clear()). Defaults to a no-op so this screen
    // still compiles/previews standalone; MainActivity wires the real store.
    onClearErrorLog: () -> Unit = {},
    // Replays the first-run walkthrough on demand (onboarding itself stays a first-run-only flow,
    // not a nav destination - this is its one other entry point). Defaults to a no-op so this screen
    // still compiles/previews standalone.
    onReplayTutorial: () -> Unit = {},
    onBrowse: (() -> Unit)? = null,
    onManage: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matching = remember(query) {
        val needle = query.trim()
        helpArticles.mapNotNull { article ->
            val entries = if (article.title.contains(needle, ignoreCase = true)) article.entries
            else article.entries.filter { it.title.contains(needle, ignoreCase = true) || it.body.contains(needle, ignoreCase = true) }
            entries.takeIf { it.isNotEmpty() }?.let { article.copy(entries = it) }
        }
    }
    val references = remember(query) {
        val needle = query.trim()
        modelFileReferences.filter {
            "Model file requirements".contains(needle, true) || it.engine.contains(needle, true) || it.text.contains(needle, true)
        }
    }
    val recommended = remember(query) {
        val needle = query.trim()
        recommendedFileReferences.filter {
            "Recommended download files".contains(needle, true) || it.engine.contains(needle, true) || it.text.contains(needle, true)
        }
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        InventorySearch(query, { query = it }, "Search Help")
        if (query.isBlank()) {
            Section("Getting a voice") {
                Body("Voices has catalogs for Hugging Face, Recommended downloads, and Piper voices.")
                if (onBrowse != null) OutlinedButton(onClick = onBrowse) { Text("Browse voices") }
                if (onManage != null) OutlinedButton(onClick = onManage) { Text("Manage downloads and imports") }
            }
            ErrorLogSection(errorLogEntries, onClearErrorLog)
            Section("Tutorial") {
                OutlinedButton(onClick = onReplayTutorial) { Text("Replay tutorial") }
            }
        }

        if (references.isNotEmpty()) HelpTopic("Model file requirements", showForSearch = query.isNotBlank()) {
            references.forEach { ReferenceEntry(it) }
        }
        if (recommended.isNotEmpty()) HelpTopic("Recommended download files", showForSearch = query.isNotBlank()) {
            recommended.forEach { ReferenceEntry(it) }
        }
        if (matching.isEmpty() && references.isEmpty() && recommended.isEmpty()) Body("No help topics match your search.")
        matching.forEach { article ->
            androidx.compose.runtime.key(article.title) {
                HelpTopic(article.title, showForSearch = query.isNotBlank()) {
                    article.entries.forEach { entry ->
                        Text(entry.title, fontWeight = FontWeight.Medium)
                        Body(entry.body)
                    }
                }
            }
        }
    }
}

// The durable error log (issue #109 + crash log): survives process death, so a model that failed to
// load/run - or a crash - on a previous run is still explainable. Only offers the viewer once
// something is recorded; the dialog is selectable + copyable ("Copy all") so the user can paste a
// full report rather than screenshot it - mirroring the Browse screen's ErrorLogDialog. [entries] is
// already newest-first (DurableErrorLog's contract), so a crash - always the freshest possible entry -
// is the first line the user sees.
//
@Composable
private fun ErrorLogSection(
    entries: List<String>,
    onClear: () -> Unit,
) {
    var showLog by remember { mutableStateOf(false) }
    Section("Error log") {
        if (entries.isEmpty()) {
            Body(
                "No errors recorded yet, including app crashes. If a model fails to load/run, or the " +
                    "app crashes, the reason shows up here.",
            )
            return@Section
        }
        Body("Copy these details when reporting a crash or a problem with speech, playback, or downloads.")
        OutlinedButton(onClick = { showLog = true }) { Text("View error log (${entries.size})") }
    }
    if (showLog) {
        ErrorLogDialog(
            entries = entries,
            onDismiss = { showLog = false },
            onClear = {
                onClear()
                showLog = false
            },
        )
    }
}

@Composable
private fun ErrorLogDialog(
    entries: List<String>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val fullText = remember(entries) { entries.joinToString("\n\n") }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy all") }
                OutlinedButton(onClick = onClear) { Text("Clear log") }
            }
        },
        title = { Text("Error log") },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    entries.forEach { entry ->
                        Text(entry, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}

@Composable
private fun Section(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun HelpTopic(title: String, showForSearch: Boolean, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (showForSearch) {
        Section(title, content)
        return
    }
    Column {
        OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text(title, Modifier.weight(1f))
            Text(if (expanded) "Hide" else "Show")
        }
        if (expanded) content()
    }
}

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

private data class HelpEntry(val title: String, val body: String)
private data class HelpArticle(val title: String, val entries: List<HelpEntry>)

private val helpArticles = listOf(
    HelpArticle("Bringing your own model", listOf(
        HelpEntry("Import model files together", "PhoneTTS inspects the graph and companion files before choosing an engine."),
    )),
    HelpArticle("Runtime compatibility", listOf(
        HelpEntry("ONNX and GGUF", "Check the engine’s graph contract and companion files before importing."),
        HelpEntry("LiteRT-LM and TensorFlow Lite", "Use the package and graph contract expected by the installed runtime. A .tflite extension alone does not identify a compatible TTS graph."),
        HelpEntry("Other exports", "Raw PyTorch checkpoints, Core ML and MLX exports need a supported Android export for this build."),
        HelpEntry("Android system voices", "The system TTS provider manages voice downloads and network settings."),
    )),
    HelpArticle("Troubleshooting", listOf(
        HelpEntry("No sound or garbled output?", "Check the speaker language and test a short matching phrase. Some engines require eSpeak NG."),
        HelpEntry("Unsupported graph?", "Use the documented architecture and export for your engine. File extensions identify the format."),
        HelpEntry("MeloTTS won't work?", "Use the MiaoMint sherpa export with tokens.txt and lexicon.txt."),
        HelpEntry("Asked to pick an engine?", "Check the graph and companion files. You can try assigning a known engine in Downloaded."),
        HelpEntry("Storage or memory error?", "Downloaded shows disk use. The Storage panel shows device RAM and model-file tools."),
    )),
)
