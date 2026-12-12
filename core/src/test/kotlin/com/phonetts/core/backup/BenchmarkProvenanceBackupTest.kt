package com.phonetts.core.backup

import com.phonetts.core.metrics.BenchmarkRecord
import com.phonetts.core.metrics.BenchmarkTestContext
import com.phonetts.core.metrics.SynthesisFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertIs

class BenchmarkProvenanceBackupTest {
    @Test
    fun backupRestoresVersionedAttemptsAndUnattributedHistory() {
        val stores = freshStores()
        val profile = BenchmarkTestContext("v2/ja/matched", "ja", "ja-JP", "speaker", "installation", "fixture")
        val key = "model-benchmark-v3:verified"
        val current = BenchmarkRecord(key, "device", 3, 0.99, profile)
        val old = BenchmarkRecord("model-benchmark-v2:historical", "device", 2, 0.7)
        val engine = BenchmarkRecord("fixture", "device", 1, 0.6)
        listOf(current, old, engine).forEach(stores.benchmarkHistory::record)
        val failure = profile.copy(failure = SynthesisFailure.INVALID_AUDIO)
        stores.benchmarkHistory.recordFailure(key, "device", 4, failure)

        val restored = freshStores()
        val exported = BackupExporter.export(stores, nowMillis = 5)
        val decoded = assertIs<BackupDecodeResult.Success>(BackupCodec.decode(BackupCodec.encode(exported)))
        BackupRestorer.restore(decoded.document, restored, RestoreMode.MERGE)

        val history = restored.benchmarkHistory
        assertEquals(failure, history.failureTest(key, "device"))
        assertNull(history.currentMeasurement(key, "device"))
        assertEquals(listOf(current), history.history(key, "device"))
        assertEquals(listOf(old), history.history(old.engineId, "device"))
        assertEquals(listOf(engine), history.history(engine.engineId, "device"))
        assertEquals(BackupCodec.encode(exported), BackupCodec.encode(BackupExporter.export(restored, nowMillis = 5)))
    }
}
