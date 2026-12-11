package com.phonetts.app.ui

import androidx.compose.runtime.Composable
import com.phonetts.core.update.ApkDownloadState
import com.phonetts.core.update.UpdateStatus

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun UpdateActions(
    update: UpdateStatus,
    download: ApkDownloadState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
) = Unit
