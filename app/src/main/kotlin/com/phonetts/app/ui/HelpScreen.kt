package com.phonetts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * In-app help: how to add a voice model, which recommended models exist (read from
 * [BuiltInCatalog] so this can never drift from the actual one-tap list), what a bring-your-own
 * model needs per engine, and troubleshooting - plus the durable error log and a way back into the
 * first-run walkthrough. Pure guidance UI: no stateful preference lives here anymore - the theme
 * picker and "About & updates" moved to Settings, since a stateful control doesn't belong on a help
 * page. It names no model fact that drives another control; the recommended list is the single
 * source of truth it derives from.
 */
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
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Section("Getting a voice") {
            Body("Voices has separate catalogs for Hugging Face, Recommended downloads, and Piper voices.")
            if (onBrowse != null) OutlinedButton(onClick = onBrowse) { Text("Browse voices") }
            if (onManage != null) OutlinedButton(onClick = onManage) { Text("Manage downloads and imports") }
        }

        ErrorLogSection(errorLogEntries, onClearErrorLog)
        Section("Tutorial") {
            OutlinedButton(onClick = onReplayTutorial) { Text("Replay tutorial") }
        }

        Section("Bringing your own model") {
            Body("Import the model and its companion files together. PhoneTTS inspects their graph and metadata before choosing an engine.")
            Engine("Piper", "rhasspy/piper-voices", "<voice>.onnx + <voice>.onnx.json from a compatible Piper VITS export.")
            Engine("KittenTTS", "KittenML/kitten-tts-nano-*", "<model>.onnx + config.json + voices.npz. Tiny, English.")
            Engine(
                "Kokoro-82M",
                "onnx-community/Kokoro-82M-v1.0-ONNX",
                "onnx/model.onnx (fp32) + config.json + tokenizer.json + voices/<name>.bin. " +
                    "Use the tested FP32 export.",
            )
            Engine(
                "MeloTTS",
                "MiaoMint/MeloTTS-ONNX",
                "A compatible language export with model.onnx + tokens.txt + lexicon.txt + metadata.json.",
            )
        }

        Section("Runtime compatibility") {
            Bullet("ONNX and GGUF describe files. A supported engine still needs the expected architecture and companion files.")
            Bullet("LiteRT-LM needs a compatible .litertlm package and runtime. Generic .tflite files do not have a TTS engine here.")
            Bullet("Raw checkpoints generally need a compatible Android export. Core ML and MLX exports have no matching runtime in this build.")
            Bullet("An installed Android system voice uses its provider's download and network settings.")
        }

        Section("Troubleshooting") {
            Q("No sound, or it's garbled?", "Check the voice language and test a short phrase. Some engines require the eSpeak NG phonemizer included in release builds.")
            Q("Unsupported graph?", "Use the export listed for your engine. A recognized file extension alone cannot verify compatibility.")
            Q(
                "MeloTTS won't work?",
                "Use the MiaoMint sherpa export (with tokens.txt/lexicon.txt), not myshell-ai/MeloTTS.",
            )
            Q(
                "It asked me to pick an engine?",
                "Review the companion files and graph requirements. If you know the intended engine, you can try assigning it from Downloaded.",
            )
            Q("Storage or memory error?", "Downloaded shows disk usage. Manage storage shows device RAM and lets you free disk space.")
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
private fun Bullet(text: String) = Text("• $text")

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Engine(
    name: String,
    repo: String,
    needs: String,
) {
    Text("• $name ($repo)", fontWeight = FontWeight.Medium)
    Body("   $needs")
}

@Composable
private fun Q(
    question: String,
    answer: String,
) {
    Text(question, fontWeight = FontWeight.Medium)
    Body("   $answer")
}
