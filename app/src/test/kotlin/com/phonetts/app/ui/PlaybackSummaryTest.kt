package com.phonetts.app.ui

import com.phonetts.core.audio.export.WavEncoder
import com.phonetts.core.model.ModelParameter
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSummaryTest {
    private val initial = TtsViewModel.UiState(exportFormat = WavEncoder())

    @Test
    fun estimatesFromTextWhileLoading() {
        val state = initial.copy(text = "word ".repeat(150), playing = true, status = "Loading voice…")
        assertEquals("Loading voice… · ~1:00 left", playbackSummary(state, state.estimatedListeningSeconds))
    }

    @Test
    fun usesSelectedSpeedWhenPausedBeforeAudioIsReady() {
        val state = initial.copy(
            text = "word ".repeat(150),
            paramValues = mapOf(ModelParameter.SPEED_ID to 2f),
            paused = true,
        )
        assertEquals("Paused · ~0:30 left", playbackSummary(state, state.estimatedListeningSeconds))
    }

    @Test
    fun usesSessionEstimateUntilMeasuredAndKeepsTimeWhenPaused() {
        val state = initial.copy(
            playing = true,
            playbackTotalMillis = 90_000,
            playbackElapsedMillis = 20_000,
            playbackPositionKnown = true,
        )
        assertEquals("~1:10 left", playbackSummary(state, 120.0))
        assertEquals("Paused · ~1:10 left", playbackSummary(state.copy(paused = true), 120.0))
        val measured = state.copy(playbackTotalExact = true)
        assertEquals("1:10 left", playbackSummary(measured, 120.0))
        assertEquals("Paused · 1:10 left", playbackSummary(measured.copy(playing = false, paused = true), 120.0))
    }
}
