package com.phonetts.app.manage

import android.net.Uri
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
internal fun ModelBackupControls(busy: Boolean, hasModels: Boolean, transfer: (Uri, Boolean) -> Unit) {
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) transfer(uri, false)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfer(uri, true)
    }
    SupportingText("Save a copy of your model files outside the app to keep them after uninstalling.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { export.launch("phonetts-models.zip") }, enabled = hasModels && !busy) { Text("Back up models") }
        TextButton(onClick = { restore.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !busy) {
            Text("Restore models")
        }
    }
    if (busy) SupportingText("Working with model files…")
}
