package com.phonetts.app.manage

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phonetts.app.StorageLocation
import com.phonetts.app.ui.theme.SupportingText

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun StorageLocationControls(description: String, busy: Boolean, select: (() -> String?) -> Unit) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            select {
                when (val result = StorageLocation.resolve(uri)) {
                    is StorageLocation.Resolution.Usable -> result.path
                    is StorageLocation.Resolution.Unusable -> error("Can't use that folder: ${result.reason}")
                }
            }
        }
    }
    SelectionContainer { SupportingText(description) }
    SupportingText("Changing location moves model folders. Files that can’t be moved stay in the old location.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picker.launch(null) }, enabled = !busy) { Text("Choose folder…") }
        TextButton(onClick = { select { null } }, enabled = !busy) { Text("Use app storage") }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
        TextButton(
            onClick = {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
            },
            enabled = !busy,
        ) { Text("Grant all files access for shared folders") }
    }
}
