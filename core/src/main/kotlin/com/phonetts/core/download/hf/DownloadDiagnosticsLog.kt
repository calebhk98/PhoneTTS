package com.phonetts.core.download.hf

import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.ErrorLogEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

enum class DiagnosticsKind {
    FAILURE,

    /** The bytes arrived and the resolver needs the user to choose an engine. */
    NO_ENGINE_YET,
    COMPLETED,
}

enum class DownloadStage(val label: String) {
    TRANSFER("Transfer failed"),
    VALIDATION("File validation failed"),
    INSTALLATION("Installation failed"),
    RECOGNITION("Engine or compatibility issue"),
    COMPLETED("Download and import completed"),
}

@Serializable
data class DiagnosticsEntry(
    val atMs: Long,
    val modelId: String,
    val kind: DiagnosticsKind,
    val detail: String,
    val technicalDetail: String? = null,
    val stage: DownloadStage? = null,
) {
    val statusLabel: String
        get() =
            stage?.label ?: when (kind) {
                DiagnosticsKind.FAILURE -> "Download or import issue"
                DiagnosticsKind.NO_ENGINE_YET -> DownloadStage.RECOGNITION.label
                DiagnosticsKind.COMPLETED -> DownloadStage.COMPLETED.label
            }
}

/** Download and import records in the shared Help error log. */
class DownloadDiagnosticsLog(private val shared: DurableErrorLog) {
    fun record(entry: DiagnosticsEntry) {
        shared.record(entry.toError())
    }

    fun entries(): List<DiagnosticsEntry> = fromErrors(shared.entries())

    fun clear() {
        shared.clear(SOURCE)
    }

    /** Import the v0.1.16 download-only JSON file once the shared store accepts it. */
    fun migrateFrom(file: File) {
        if (!file.isFile) return
        val legacy =
            runCatching {
                Json.decodeFromString(ListSerializer(DiagnosticsEntry.serializer()), file.readText())
            }.getOrNull() ?: return
        if (shared.merge(legacy.map { it.toError() })) file.delete()
    }

    private fun DiagnosticsEntry.toError(): ErrorLogEntry =
        ErrorLogEntry(
            atMs,
            SOURCE,
            detail,
            modelId,
            detail = technicalDetail,
            isFailure = kind == DiagnosticsKind.FAILURE,
            category = stage?.name ?: DownloadStage.COMPLETED.name.takeIf { kind == DiagnosticsKind.COMPLETED },
        )

    companion object {
        const val SOURCE = "download"

        fun fromErrors(entries: List<ErrorLogEntry>): List<DiagnosticsEntry> =
            entries.filter { it.source == SOURCE }.map {
                val stage = DownloadStage.entries.firstOrNull { stage -> stage.name == it.category }
                val kind =
                    when {
                        it.isFailure -> DiagnosticsKind.FAILURE
                        stage == DownloadStage.COMPLETED -> DiagnosticsKind.COMPLETED
                        else -> DiagnosticsKind.NO_ENGINE_YET
                    }
                DiagnosticsEntry(it.atMs, it.subject.orEmpty(), kind, it.message, it.detail, stage)
            }
    }
}
