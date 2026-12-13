package com.phonetts.core.download.hf

import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.InMemoryDurableStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadDiagnosticsLogTest {
    private fun tempLogFile(): File {
        val dir = Files.createTempDirectory("diagnostics").toFile()
        return File(dir, "diagnostics.json")
    }

    @Test
    fun startsEmptyWhenNoFileExistsYet() {
        val log = DownloadDiagnosticsLog(DurableErrorLog(InMemoryDurableStore()))
        assertTrue(log.entries().isEmpty())
    }

    @Test
    fun recordsAndPersistsEntriesNewestFirst() {
        val log = DownloadDiagnosticsLog(DurableErrorLog(InMemoryDurableStore()))
        log.record(
            DiagnosticsEntry(atMs = 1L, modelId = "owner/first", kind = DiagnosticsKind.FAILURE, detail = "boom"),
        )
        log.record(
            DiagnosticsEntry(
                atMs = 2L,
                modelId = "owner/second",
                kind = DiagnosticsKind.NO_ENGINE_YET,
                detail = "no engine",
            ),
        )

        val entries = log.entries()
        assertEquals(2, entries.size)
        assertEquals("owner/second", entries.first().modelId, "most recent entry should be first")
        assertEquals("owner/first", entries.last().modelId)
    }

    @Test
    fun survivesACleanReloadFromANewInstance() {
        val store = InMemoryDurableStore()
        DownloadDiagnosticsLog(DurableErrorLog(store)).record(
            DiagnosticsEntry(
                atMs = 5L,
                modelId = "owner/repo",
                kind = DiagnosticsKind.FAILURE,
                detail = "connection abort",
            ),
        )

        val reloaded = DownloadDiagnosticsLog(DurableErrorLog(store)).entries()
        assertEquals(1, reloaded.size)
        assertEquals("connection abort", reloaded.single().detail)
    }

    @Test
    fun retainsCompletedValidationAndTransferEventsAcrossReopen() {
        val store = InMemoryDurableStore()
        val log = DownloadDiagnosticsLog(DurableErrorLog(store))
        val events =
            listOf(
                DiagnosticsEntry(1, "legacy", DiagnosticsKind.FAILURE, "old event"),
                DiagnosticsEntry(2, "network", DiagnosticsKind.FAILURE, "socket error", stage = DownloadStage.TRANSFER),
                DiagnosticsEntry(
                    3,
                    "partial",
                    DiagnosticsKind.NO_ENGINE_YET,
                    "missing",
                    stage = DownloadStage.VALIDATION,
                ),
                DiagnosticsEntry(4, "complete", DiagnosticsKind.COMPLETED, "imported", stage = DownloadStage.COMPLETED),
            )
        events.forEach(log::record)
        val reloaded = DownloadDiagnosticsLog(DurableErrorLog(store)).entries()
        assertEquals(events.reversed(), reloaded)
        assertEquals("Download or import issue", reloaded.last().statusLabel)
    }

    @Test
    fun migratesLegacyFileAndLeavesOtherErrorsIntactWhenCleared() {
        val file = tempLogFile()
        val store = DurableErrorLog(InMemoryDurableStore())
        val log = DownloadDiagnosticsLog(store)
        file.writeText("""[{"atMs":1,"modelId":"repo","kind":"FAILURE","detail":"HTTP 404"}]""")
        store.record(2L, "reader", "generation failed")

        log.migrateFrom(file)

        assertTrue(!file.exists())
        assertEquals("HTTP 404", log.entries().single().detail)
        assertEquals(listOf("reader", "download"), store.entries().map { it.source })
        log.clear()
        assertEquals("reader", store.entries().single().source)
    }

    @Test
    fun clearRemovesEveryEntry() {
        val log = DownloadDiagnosticsLog(DurableErrorLog(InMemoryDurableStore()))
        log.record(DiagnosticsEntry(atMs = 1L, modelId = "owner/repo", kind = DiagnosticsKind.FAILURE, detail = "x"))

        log.clear()

        assertTrue(log.entries().isEmpty())
    }

    @Test
    fun boundsEntryCountSoTheLogCannotGrowUnbounded() {
        val log = DownloadDiagnosticsLog(DurableErrorLog(InMemoryDurableStore()))
        repeat(150) { i ->
            val entry =
                DiagnosticsEntry(atMs = i.toLong(), modelId = "repo$i", kind = DiagnosticsKind.FAILURE, detail = "x")
            log.record(entry)
        }

        assertEquals(100, log.entries().size)
        assertEquals("repo149", log.entries().first().modelId, "newest entries are kept, oldest dropped")
    }
}
