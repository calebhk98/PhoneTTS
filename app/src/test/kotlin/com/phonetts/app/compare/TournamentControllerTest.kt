package com.phonetts.app.compare

import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.PlaybackPhase
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.FavoritesStore
import com.phonetts.core.store.InMemoryDurableStore
import com.phonetts.core.testing.testDescriptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class TournamentControllerTest {
    @Test
    fun allFailuresIncludingAnUntestedByeProduceNoChampion() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 3) {
            when (it) {
                "a" -> emptyFlow()
                "b" -> flowOf(floatArrayOf(Float.NaN))
                else -> flow { throw IllegalStateException("native failure", IllegalArgumentException("root cause")) }
            }
        }
        run.controller.start()
        runCurrent()

        assertTrue(run.state.complete)
        assertTrue(run.state.revealedRanking.isEmpty())
        assertEquals(run.state.roster.map { it.label }.toSet(), run.state.disqualified.toSet())
        assertTrue(run.state.status.orEmpty().contains("No champion"))
        val errors = DurableErrorLog(run.store).entries()
        assertEquals(3, errors.size)
        assertTrue(errors.all { it.operationId == run.state.operationId })
        assertTrue(errors.any { it.detail.orEmpty().contains("root cause") })
    }

    @Test
    fun soleSuccessfulVoiceAdvancesWithoutAJudgedWin() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 5) { if (it == "c") validAudio() else flowOf(floatArrayOf()) }
        run.controller.start()
        runCurrent()

        assertTrue(run.state.complete)
        val sole = run.state.revealedRanking.single()
        assertEquals("c", sole.modelId)
        assertEquals(0, sole.winsRecorded)
        assertEquals(4, run.state.disqualified.size)
        assertTrue(run.state.status.orEmpty().startsWith("Only successful contender"))
    }

    @Test
    fun partiallyFailedTournamentRanksOnlyVoicesWithValidAudio() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 5) { if (it in setOf("a", "e")) validAudio() else emptyFlow() }
        run.controller.start()
        runCurrent()

        assertTrue(run.state.canPick)
        run.controller.pickWinner(1)
        runCurrent()

        assertTrue(run.state.complete)
        assertEquals(setOf("a", "e"), run.state.revealedRanking.map { it.modelId }.toSet())
        assertEquals(listOf(1, 0), run.state.revealedRanking.map { it.winsRecorded })
        assertEquals(3, run.state.disqualified.size)
    }

    @Test
    fun newTournamentClearsResultsReleasesAudioAndStartsAgain() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 4) { validAudio() }
        run.controller.start()
        runCurrent()
        repeat(3) {
            assertTrue(run.state.canPick)
            run.controller.pickWinner(1)
            runCurrent()
        }
        assertTrue(run.state.complete)
        assertEquals(listOf(2, 1, 0, 0), run.state.revealedRanking.map { it.winsRecorded })
        val firstRun = run.state.operationId
        run.controller.replayEntry(run.state.revealedRanking.first().entryId)
        runCurrent()
        val oldAudio = run.played.toList()
        assertTrue(oldAudio.isNotEmpty())

        run.controller.stop()
        runCurrent()
        assertEquals(CompareViewModel.TournamentUiState(roster = run.state.roster), run.state)
        assertTrue(oldAudio.all { it.count.value == 0 })
        run.controller.removeEntry(run.state.roster.last().id)
        run.controller.start()
        runCurrent()

        assertNotEquals(firstRun, run.state.operationId)
        assertTrue(run.state.canPick)
        assertFalse(run.state.complete)
        assertEquals(3, run.state.roster.size)
        repeat(2) {
            run.controller.pickWinner(1)
            runCurrent()
        }
        assertTrue(run.state.complete)
        assertEquals(3, run.state.revealedRanking.size)
    }

    @Test
    fun stoppingCancelsOutstandingGenerationWithoutRecordingAFailure() = runTest {
        var cancelled = false
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 2) {
            flow {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        run.controller.start()
        runCurrent()
        run.controller.stop()
        runCurrent()

        assertTrue(cancelled)
        assertFalse(run.state.running)
        assertTrue(DurableErrorLog(run.store).entries().isEmpty())
    }

    @Test
    fun switchingReadyClipsCancelsPlaybackAndVotingDoesNotWaitForCompletion() = runTest {
        val generated = mutableListOf<String>()
        var cancelled = 0
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 4, audition = {
            try {
                awaitCancellation()
            } finally {
                cancelled++
            }
        }) {
            generated += it
            validAudio()
        }
        run.controller.start()
        runCurrent()
        assertTrue(run.state.canPick)
        assertTrue(run.played.isEmpty())

        run.controller.replayEntry(requireNotNull(run.state.slot1Id))
        runCurrent()
        assertEquals(1, run.state.playingSlot)
        run.controller.replayEntry(requireNotNull(run.state.slot2Id))
        runCurrent()
        assertEquals(2, run.state.playingSlot)
        assertEquals(1, cancelled)

        run.controller.pickWinner(2)
        runCurrent()
        assertEquals(2, cancelled)
        assertEquals(null, run.state.playingSlot)
        assertEquals(4, generated.distinct().size)
        assertEquals(4, generated.size)
    }

    @Test
    fun readyClipCanPauseResumeAndSeekWithoutRegeneration() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 2, audition = { awaitCancellation() }) {
            flowOf(FloatArray(24_000) { 0.25f })
        }
        run.controller.start()
        runCurrent()
        val first = requireNotNull(run.state.slot1Id)
        val second = requireNotNull(run.state.slot2Id)

        run.controller.toggleAudition(first)
        runCurrent()
        run.controller.toggleAudition(first)
        assertTrue(run.state.auditionPaused)
        run.controller.toggleAudition(first)
        assertFalse(run.state.auditionPaused)
        assertEquals(listOf(true, false), run.pauses)

        run.controller.seekAudition(second, 1)
        run.controller.toggleAudition(second)
        runCurrent()
        assertEquals(2, run.state.playingSlot)
        assertEquals(1, run.playbackStarts.last())
        assertEquals(1, run.state.clipPositions[second])
        assertTrue(run.state.clipElapsedSeconds.getValue(second) > 0.0)

        run.controller.replayEntry(second)
        runCurrent()
        assertEquals(0, run.playbackStarts.last())
        assertEquals(2, run.state.generation.values.count { it == InferencePhase.READY })
        run.controller.stop()
    }

    @Test
    fun setupUsesCeilingOfLogTwoForSingleElimination() {
        assertEquals(3, tournamentRoundCount(8))
        assertEquals(5, tournamentRoundCount(32))
        assertEquals(6, tournamentRoundCount(57))
    }

    @Test
    fun latePlaybackUpdateFromAnAbandonedRunCannotOverwriteTheNewPairing() = runTest {
        val observers = mutableListOf<(PlaybackPhase, Throwable?) -> Unit>()
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 2, trackedPlay = { observer ->
            observers += observer
            observer(PlaybackPhase.PLAYING, null)
            awaitCancellation()
        }) { validAudio() }
        run.controller.start()
        runCurrent()
        run.controller.replayEntry(requireNotNull(run.state.slot1Id))
        runCurrent()
        val stale = observers.single()
        run.controller.stop()
        run.controller.start()
        runCurrent()
        val current = run.state
        stale(PlaybackPhase.COMPLETED, null)
        assertEquals(current, run.state)
        run.controller.stop()
    }

    @Test
    fun priorModelFlagsStayHiddenAndEntryFlagsCommitAfterReveal() = runTest {
        val run = Fixture(backgroundScope, StandardTestDispatcher(testScheduler), 2) { validAudio() }
        val favorites = run.favorites
        favorites.flagModel("a", "Existing private reason", 1)
        run.controller.start()
        runCurrent()

        assertTrue(run.state.canPick)
        assertFalse(run.state.slot1Flagged)
        assertFalse(run.state.slot2Flagged)
        val slot = if (run.state.slot1Id == run.state.roster.first { it.descriptor.modelId == "b" }.id) 1 else 2
        run.controller.flagSlot(slot)
        assertFalse(FavoritesStore(run.store).isFlagged("b"))
        assertTrue(if (slot == 1) run.state.slot1Flagged else run.state.slot2Flagged)
        run.controller.flagSlot(slot)
        assertFalse(if (slot == 1) run.state.slot1Flagged else run.state.slot2Flagged)
        run.controller.flagSlot(slot)
        run.controller.pickWinner(1)
        runCurrent()

        assertTrue(run.state.complete)
        assertEquals(listOf("b"), run.state.flaggedReview.map { it.modelId })
        assertTrue(FavoritesStore(run.store).isFlagged("a"))
        assertTrue(FavoritesStore(run.store).isFlagged("b"))
    }

    private class Fixture(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        count: Int,
        audition: suspend () -> Unit = {},
        trackedPlay: (suspend ((PlaybackPhase, Throwable?) -> Unit) -> Unit)? = null,
        audio: (String) -> Flow<FloatArray>,
    ) {
        val store = InMemoryDurableStore()
        val favorites = FavoritesStore(store)
        val played = mutableListOf<GeneratedAudio>()
        val playbackStarts = mutableListOf<Int>()
        val pauses = mutableListOf<Boolean>()
        var state = CompareViewModel.TournamentUiState()
            private set
        val controller = TournamentController(
            scope = scope,
            generate = { descriptor, _, _, phase ->
                flow {
                    phase(InferencePhase.GENERATING)
                    audio(descriptor.modelId).collect { emit(it) }
                }
            },
            play = { generated, _, _, from, _, observer ->
                playbackStarts += from
                if (trackedPlay == null) {
                    played += generated
                    observer(PlaybackPhase.PLAYING, null)
                    audition()
                    observer(PlaybackPhase.COMPLETED, null)
                } else {
                    trackedPlay(observer)
                }
            },
            save = { _, _, _ -> error("unexpected save") },
            currentText = { "Tournament example." },
            currentState = { state },
            update = { state = it(state) },
            errorLog = DurableErrorLog(store),
            favorites = favorites,
            modelLabel = { it },
            deleteModel = { error("unexpected delete") },
            random = Random(0),
            setPlaybackPaused = { pauses += it },
            ioDispatcher = ioDispatcher,
        )

        init {
            controller.addAllModels(('a' until ('a' + count)).map { testDescriptor(it.toString(), "test") })
        }
    }

    private fun validAudio() = flowOf(floatArrayOf(0.25f, -0.25f))
}
