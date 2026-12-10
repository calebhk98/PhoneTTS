package com.phonetts.engines.pockettts

import com.phonetts.engines.common.testing.assertCreatesMatchingEngine
import com.phonetts.engines.common.testing.assertSingleDiscoveredProvider
import kotlin.test.Test

class PocketTtsEngineProviderTest {
    @Test
    fun `engine is discovered and constructible without a native runtime`() {
        assertCreatesMatchingEngine(assertSingleDiscoveredProvider<PocketTtsEngineProvider>("pockettts"))
    }
}
