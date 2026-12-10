package com.phonetts.engines.kokoromediapipe

import com.phonetts.engines.common.testing.assertCreatesMatchingEngine
import com.phonetts.engines.common.testing.assertSingleDiscoveredProvider
import kotlin.test.Test

class KokoroMediaPipeEngineProviderTest {
    @Test
    fun `engine is discovered and constructible without a native runtime`() {
        assertCreatesMatchingEngine(assertSingleDiscoveredProvider<KokoroMediaPipeEngineProvider>("kokoromediapipe"))
    }
}
