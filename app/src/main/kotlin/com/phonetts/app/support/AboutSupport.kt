package com.phonetts.app.support

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.phonetts.app.AppGraph
import com.phonetts.app.BuildConfig
import com.phonetts.app.device.DeviceInfo
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.format.ByteFormat
import com.phonetts.core.model.ModelDescriptor

private const val SUPPORT_EMAIL = "calebhk98@gmail.com"
private val publicRepoId = Regex("[A-Za-z0-9_.-]{1,96}/[A-Za-z0-9_.-]{1,96}")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutSupport(
    version: String,
    repoUrl: String,
    selected: ModelDescriptor?,
) {
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<AboutDialog?>(null) }
    Text("PhoneTTS $version")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { dialog = AboutDialog.CHANGES }) { Text("What's New") }
        TextButton(onClick = { dialog = AboutDialog.BUG }) { Text("Report a bug") }
        SupportLink("Request a feature", issueDraft(repoUrl, "Feature request", "What would help?\n\nHow would you use it?"))
        SupportLink("Report a model", issueDraft(repoUrl, "Model report", "Public model repository URL\n\nWhat should we review?"))
        SupportLink("Contact developer", "mailto:$SUPPORT_EMAIL")
        SupportLink("Privacy policy", "https://${AppGraph.REPO_OWNER}.github.io/${AppGraph.REPO_NAME}/privacy/")
        TextButton(onClick = { dialog = AboutDialog.LICENSES }) { Text("Open-source licenses") }
        SupportLink("Source code", repoUrl)
        SupportLink("Documentation", "$repoUrl#readme")
    }

    when (dialog) {
        AboutDialog.BUG -> BugReportDialog(
            preview = { buildDiagnosticPreview(context, version, selected) },
            open = { body ->
                browser.openUri(issueDraft(repoUrl, "Bug report", body))
                dialog = null
            },
            onClose = { dialog = null },
        )
        AboutDialog.CHANGES, AboutDialog.HISTORY, AboutDialog.LICENSES -> {
            val current = requireNotNull(dialog)
            AboutTextDialog(
                current,
                openHistory = { dialog = AboutDialog.HISTORY },
                onClose = { dialog = null },
            )
        }
        null -> Unit
    }
}

@Composable
private fun SupportLink(label: String, destination: String) {
    val browser = LocalUriHandler.current
    TextButton(onClick = { browser.openUri(destination) }) { Text(label) }
}

@Composable
private fun BugReportDialog(preview: () -> String, open: (String) -> Unit, onClose: () -> Unit) {
    var diagnostics by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Report a bug") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SupportingText("Describe the problem and steps to reproduce it. Submitted GitHub issues are public.")
                TextButton(onClick = { diagnostics = if (diagnostics == null) preview() else null }) {
                    Text(if (diagnostics == null) "Preview optional diagnostics" else "Remove diagnostics")
                }
                diagnostics?.let { text ->
                    SelectionContainer { Text(text) }
                    SupportingText("Opening the draft sends the fields above to GitHub.")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val template = "What happened?\n\nSteps to reproduce\n\nWhat did you expect?\n"
                open(template + (diagnostics?.let { "\nDevice and app details\n\n$it" } ?: ""))
            }) { Text("Open GitHub draft") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun AboutTextDialog(dialog: AboutDialog, openHistory: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val text = remember(dialog) {
        runCatching { context.assets.open(dialog.asset).bufferedReader().use { it.readText() } }
            .getOrDefault("This build has no copy of this document.")
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(dialog.title) },
        text = {
            SelectionContainer {
                Text(text.lineSequence().joinToString("\n") { line -> line.trimStart('#').trimStart() },
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = {
            if (dialog == AboutDialog.CHANGES) TextButton(onClick = openHistory) { Text("Release history") }
        },
    )
}

private fun issueDraft(repo: String, title: String, body: String): String =
    Uri.parse("$repo/issues/new").buildUpon().appendQueryParameter("title", title)
        .appendQueryParameter("body", body).build().toString()

private fun buildDiagnosticPreview(context: Context, version: String, selected: ModelDescriptor?): String = buildString {
    appendLine("PhoneTTS $version (${BuildConfig.FLAVOR})")
    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("Device ${DeviceInfo.name}")
    appendLine("Available memory ${ByteFormat.format(DeviceInfo.availableRamBytes(context))}")
    selected?.let {
        appendLine("Engine ${it.engineId}")
        it.source?.repoId?.takeIf(publicRepoId::matches)?.let { repo -> appendLine("Model repository $repo") }
    }
}.trimEnd()

private enum class AboutDialog(val title: String, val asset: String = "") {
    BUG("Report a bug"),
    CHANGES("What's New", "whats-new.md"),
    HISTORY("Release history", "changelog.md"),
    LICENSES("Open-source licenses", "licenses/NOTICE.md"),
}
