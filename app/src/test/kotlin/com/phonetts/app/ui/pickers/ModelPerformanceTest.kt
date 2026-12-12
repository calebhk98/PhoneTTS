package com.phonetts.app.ui.pickers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPerformanceTest {
    @Test
    fun strictRealtimeFilterRequiresCurrentMeasurablePerformance() {
        assertTrue(ModelPerformance(0.99, failed = false).fasterThanRealtime)
        listOf(1.0, 1.01, 0.0, Double.NaN, Double.POSITIVE_INFINITY, null).forEach { rtf ->
            assertFalse(ModelPerformance(rtf, failed = false).fasterThanRealtime)
        }
        assertFalse(ModelPerformance(0.29, failed = true).fasterThanRealtime)
    }
}
