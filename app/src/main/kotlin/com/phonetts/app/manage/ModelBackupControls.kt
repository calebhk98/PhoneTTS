package com.phonetts.app.manage

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.phonetts.core.format.ByteFormat
import kotlinx.coroutines.delay
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.phonetts.app.ui.theme.SupportingText

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ModelBackupControls(
    busy: Boolean,
    hasModels: Boolean,
    operation: ModelManagementViewModel.BackupOperation?,
    transfer: (Uri, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) transfer(uri, false)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfer(uri, true)
    }
    SupportingText("Model-file ZIP · Choose a backup destination. Restore keeps existing model folders.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { export.launch("phonetts-models.zip") }, enabled = hasModels && !busy) { Text("Back up models") }
        TextButton(onClick = { restore.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !busy) {
            Text("Restore models")
        }
    }
    if (operation != null) ModelBackupProgress(operation, onCancel)
}


@Composable
internal fun ModelBackupProgress(operation: ModelManagementViewModel.BackupOperation, onCancel: () -> Unit) {
    val elapsed by produceState(0L, operation.startedAt) {
        while (true) {
            value = (SystemClock.elapsedRealtime() - operation.startedAt) / 1_000
            delay(1_000)
        }
    }
    val progress = operation.progress
    val totalBytes = progress?.totalBytes?.takeIf { it > 0 }
    val totalFiles = progress?.totalFiles
    val remaining = operation.estimatedRemainingSeconds(elapsed)
    val title = when {
        operation.finalizing -> if (operation.restore) "Installing model folders" else "Finishing backup archive"
        operation.stopping -> "Stopping model-file transfer…"
        operation.restore -> "Restoring model files"
        else -> "Backing up model files"
    }
    Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    val fraction = when {
        progress == null -> null
        totalBytes != null -> progress.bytesTransferred.toDouble() / totalBytes
        totalFiles != null && totalFiles > 0 -> progress.filesCompleted.toDouble() / totalFiles
        else -> null
    }
    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { fraction.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    SupportingText(buildList {
        add("${elapsed / 60}m ${elapsed % 60}s elapsed")
        if (progress != null) {
            add(if (totalFiles == null) "${progress.filesCompleted} files" else "${progress.filesCompleted} / $totalFiles files")
            val bytes = ByteFormat.format(progress.bytesTransferred)
            add(if (totalBytes == null) "$bytes transferred" else "$bytes / ${ByteFormat.format(totalBytes)}")
        }
    }.joinToString(" · "))
    if (remaining != null) {
        SupportingText("~${remaining / 60}m ${remaining % 60}s left" +
            (operation.originalEstimateSeconds?.let { " · ~${it / 60}m ${it % 60}s originally" } ?: ""))
    }
    progress?.currentFile?.let { SupportingText(it) }
    TextButton(onClick = onCancel, enabled = !operation.stopping && !operation.finalizing) { Text("Cancel transfer") }
}
