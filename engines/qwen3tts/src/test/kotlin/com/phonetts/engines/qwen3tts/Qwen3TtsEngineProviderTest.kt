package com.phonetts.engines.qwen3tts

import com.phonetts.engines.common.testing.assertCreatesMatchingEngine
import com.phonetts.engines.common.testing.assertSingleDiscoveredProvider
import kotlin.test.Test

class Qwen3TtsEngineProviderTest {
    @Test
    fun `engine is discovered and constructible without a native runtime`() {
        assertCreatesMatchingEngine(assertSingleDiscoveredProvider<Qwen3TtsEngineProvider>("qwen3tts"))
    }
}
