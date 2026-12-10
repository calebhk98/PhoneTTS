package com.phonetts.engines.phonon

import com.phonetts.engines.common.testing.assertCreatesMatchingEngine
import com.phonetts.engines.common.testing.assertSingleDiscoveredProvider
import kotlin.test.Test

class PhononEngineProviderTest {
    @Test
    fun `engine is discovered and constructible without a native runtime`() {
        assertCreatesMatchingEngine(assertSingleDiscoveredProvider<PhononEngineProvider>("phonon"))
    }
}
