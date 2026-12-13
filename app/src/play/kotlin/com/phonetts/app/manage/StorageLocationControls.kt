package com.phonetts.app.manage

import android.os.Environment
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.phonetts.app.ui.theme.SupportingText
import java.io.File

@Composable
internal fun StorageLocationControls(description: String, busy: Boolean, select: (() -> String?) -> Unit) {
    val context = LocalContext.current
    var drives by remember { mutableStateOf<List<File>?>(null) }
    SelectionContainer { SupportingText(description) }
    SupportingText("Changing location moves model folders. Files that can’t be moved stay in the old location.")
    val scope = rememberCoroutineScope()
    val mounted by produceState(true, description) {
        if (description.startsWith("/")) value = withContext(Dispatchers.IO) { mountedRemovable(File(description)) }
    }
    TextButton(onClick = {
        scope.launch {
            drives = withContext(Dispatchers.IO) { context.getExternalFilesDirs(null).filterNotNull().filter(::mountedRemovable) }
        }
    }, enabled = !busy) {
        Text("Find removable storage")
    }
    drives?.let { available ->
        if (available.isEmpty()) SupportingText("Android found no writable removable storage.")
        available.forEachIndexed { index, folder ->
            TextButton(
                onClick = {
                    select {
                        check(mountedRemovable(folder)) { "That storage is no longer available." }
                        folder.path
                    }
                },
                enabled = !busy && description != folder.path,
            ) { Text("Use removable storage ${index + 1}") }
        }
    }
    if (description.startsWith("/")) {
        if (!mounted) SupportingText("Model storage is disconnected. Reinsert it to use or move those models.")
        TextButton(onClick = { select { null } }, enabled = !busy) { Text("Use internal app storage") }
    }
}

private fun mountedRemovable(directory: File): Boolean = runCatching {
    Environment.isExternalStorageRemovable(directory) &&
        Environment.getExternalStorageState(directory) == Environment.MEDIA_MOUNTED &&
        directory.isDirectory && directory.canWrite()
}.getOrDefault(false)
