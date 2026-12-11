package com.phonetts.app.speech

import com.phonetts.core.update.ApkDownloadState
import com.phonetts.core.update.UpdateStatus
import kotlinx.coroutines.flow.StateFlow

internal interface AppUpdateController {
    data class State(
        val update: UpdateStatus? = null,
        val updateCheckStatus: String? = null,
        val updateDownload: ApkDownloadState = ApkDownloadState.Idle,
    )

    val state: StateFlow<State>

    fun checkForUpdate(announce: Boolean)

    fun downloadUpdate()

    fun cancelUpdateDownload()

    fun dismissUpdate()
}
