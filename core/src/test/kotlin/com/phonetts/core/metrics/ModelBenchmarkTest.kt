package com.phonetts.core.metrics

import com.phonetts.core.model.ModelSource
import com.phonetts.core.prefs.InMemoryPreferenceStore
import com.phonetts.core.testing.testDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelBenchmarkTest {
    @Test
    fun separatesInstallationsAndRevisionsEvenWhenNamesMatch() {
        val one = testDescriptor("one", "piper").copy(displayName = "model")
        val two = one.copy(modelId = "two")
        val variant = one.copy(source = ModelSource("example/model", "abc", "quantized"))
        assertNotEquals(ModelBenchmark.key(one), ModelBenchmark.key(two))
        assertNotEquals(ModelBenchmark.key(one), ModelBenchmark.key(variant))
        assertNotEquals(
            ModelBenchmark.key(variant),
            ModelBenchmark.key(variant.copy(source = variant.source?.copy(revision = "def"))),
        )
        assertEquals(ModelBenchmark.key(one), ModelBenchmark.key(one.copy(displayName = "renamed")))
    }

    @Test
    fun failedAttemptDoesNotEraseSuccessOrAttributeLegacySamples() {
        val model = testDescriptor("one", "piper")
        val store = BenchmarkHistory(InMemoryPreferenceStore())
        val key = ModelBenchmark.key(model)
        store.record(BenchmarkRecord("piper", "device", 1, 0.29))
        assertNull(store.currentMeasurement(key, "device"))

        val earlier = BenchmarkRecord(key, "device", 2, 0.99)
        store.record(earlier)
        store.recordFailure(key, "device", 3)
        assertTrue(store.latestAttemptFailed(key, "device"))
        assertNull(store.currentMeasurement(key, "device"))
        assertEquals(listOf(earlier), store.history(key, "device"))
        assertEquals(0.29, store.history("piper", "device").single().realTimeFactor)

        val recovered = earlier.copy(timestampMillis = 4, realTimeFactor = 1.01)
        store.record(recovered)
        assertEquals(recovered, store.currentMeasurement(key, "device"))
    }
}
