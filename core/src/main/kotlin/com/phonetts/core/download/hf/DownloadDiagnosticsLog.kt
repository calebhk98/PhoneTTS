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
}

@Serializable
data class DiagnosticsEntry(
    val atMs: Long,
    val modelId: String,
    val kind: DiagnosticsKind,
    val detail: String,
    val technicalDetail: String? = null,
)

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
        )

    companion object {
        const val SOURCE = "download"

        fun fromErrors(entries: List<ErrorLogEntry>): List<DiagnosticsEntry> =
            entries.filter { it.source == SOURCE }.map {
                val kind = if (it.isFailure) DiagnosticsKind.FAILURE else DiagnosticsKind.NO_ENGINE_YET
                DiagnosticsEntry(it.atMs, it.subject.orEmpty(), kind, it.message, it.detail)
            }
    }
}
