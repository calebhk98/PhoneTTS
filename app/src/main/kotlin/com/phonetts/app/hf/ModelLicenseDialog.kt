package com.phonetts.app.hf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.download.hf.HfEndpoints
import com.phonetts.core.download.hf.HfModelInfo
import kotlinx.coroutines.CancellationException

internal data class ModelLicenseTarget(val name: String, val repoId: String, val tags: List<String> = emptyList())

@Composable
internal fun ModelLicenseDialog(
    target: ModelLicenseTarget,
    load: suspend (String) -> HfModelInfo,
    onClose: () -> Unit,
) {
    val browser = LocalUriHandler.current
    var info by remember(target) { mutableStateOf(HfModelInfo(target.repoId, tags = target.tags)) }
    var loading by remember(target) { mutableStateOf(true) }
    LaunchedEffect(target) {
        try {
            info = load(target.repoId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep any metadata delivered with search results when the detail request fails.
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(target.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(target.repoId)
                SupportingText("Publisher · ${info.publisher ?: "Unknown"}")
                val license = info.licenseId ?: if (loading) "Checking…" else "Unknown"
                SupportingText("Repository license · $license")
                info.licenseName?.let { SupportingText(it) }
                info.knownRestrictions.forEach { SupportingText(it) }
                if (info.requiresAccess) SupportingText("The publisher requires access approval or terms acceptance on Hugging Face.")
                TextButton(onClick = { browser.openUri(HfEndpoints.modelPageUrl(target.repoId)) }) { Text("Open model card") }
                info.licenseLink?.let { url ->
                    TextButton(onClick = { browser.openUri(url) }) { Text("Open publisher license") }
                }
                SupportingText(
                    "Third-party models are subject to their own terms. Check the model card and any license " +
                        "for the specific files or voice you download. You are responsible for how you use them.",
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
