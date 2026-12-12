package com.phonetts.app.compare

import com.phonetts.app.speech.VoicePickerPreview
import com.phonetts.core.audio.AudioSink
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.phonetts.core.metrics.SynthesisOperation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonetts.app.ui.pickers.hasOlderHistory
import com.phonetts.app.ui.pickers.modelPerformance
import com.phonetts.app.AppGraph
import com.phonetts.app.benchmark.BenchmarkViewModel
import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.diagnostics.recordFailure
import com.phonetts.app.diagnostics.traceSpeech
import com.phonetts.app.speech.SpeechPlayer
import com.phonetts.core.audio.buffer.ChunkSpill
import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.audio.export.WavEncoder
import com.phonetts.core.audio.requireSpeechPcm
import com.phonetts.core.compare.Tournament
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.metrics.BenchmarkEta
import com.phonetts.core.metrics.ListeningTimeEstimator
import com.phonetts.core.metrics.ModelBenchmark
import com.phonetts.core.metrics.WordCounter
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.PlaybackPhase
import com.phonetts.core.speech.SpeechSession
import com.phonetts.core.store.FavoritesStore
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NANOS_PER_SECOND = 1_000_000_000.0

/**
 * Drives the opt-in A/B compare screen (issue #19-6) - a dedicated, off-the-main-flow screen the
 * owner asked for ("an option, a new screen or toggle, not default"). Lets the user pick a model +
 * voice for A and for B (from [com.phonetts.core.registry.ModelCatalog]/[ModelDescriptor.voices] -
 * SSOT, nothing hardcoded), synthesize the SAME text on each through the exact one generation path
 * ([com.phonetts.core.engine.VoiceEngine.synthesize], spec §6.1), then audition either cached clip.
 * The shared inference lane can render B while a ready A clip is playing.
 */
class CompareViewModel(
    private val graph: AppGraph,
    initialText: String,
    private val player: SpeechPlayer = SpeechPlayer.shared,
) : ViewModel() {
    /** One side's (A or B) model+voice choice. Voices always come from [ModelDescriptor.voices]. */
    data class Selection(
        val descriptor: ModelDescriptor?,
        val voiceId: String?,
    ) {
        val voices: List<Voice> get() = descriptor?.voices ?: emptyList()
    }

    enum class Slot { A, B }

    /**
     * One roster entry for tournament mode (issue #11): a model+voice pick the user added to the
     * bracket, plus a caller-unique [id] the [Tournament] engine tracks it by. [label] is the
     * REVEALED identity string - the tournament UI must only read it for the roster-building list
     * (before judging starts) and the final ranking (after judging ends), never while a match is
     * being judged, which is what keeps the comparison blind.
     */
    data class TournamentEntry(
        val id: String,
        val descriptor: ModelDescriptor,
        val voiceId: String,
    ) {
        val label: String
            get() {
                val voiceName = descriptor.voices.firstOrNull { it.id == voiceId }?.name ?: voiceId
                return "${descriptor.displayName} - $voiceName"
            }
    }

    /** One row of the final, identity-revealed standings once a tournament completes. */
    data class RevealedRankRow(
        val place: Int,
        val label: String,
        val winsRecorded: Int,
        /** Measured real-time factor for this successfully generated voice. */
        val realTimeFactor: Double,
        /** The contender id, so the revealed row can still replay/save its cached audio (below). */
        val entryId: String,
        /** The model id behind this row, so the results page can favorite it (issue #113c). */
        val modelId: String,
        val voiceId: String,
    )

    /** One flagged/downvoted model surfaced on the results page for deletion or export (issue #113d).
     * Only built once the tournament completes, so revealing the identifying [label] stays blind-safe. */
    data class FlaggedReviewRow(
        val modelId: String,
        val label: String,
    )

    /**
     * Tournament-mode UI state. Deliberately carries only anonymized slot numbers (1/2) while a
     * match is in progress - no [TournamentEntry]/[ModelDescriptor] reference lives here during
     * judging, so the blind comparison is enforced by what data even reaches Compose, not just by
     * screen code discipline. Identities only appear again in [revealedRanking] once [complete].
     */
    data class TournamentUiState(
        val roster: List<TournamentEntry> = emptyList(),
        val running: Boolean = false,
        val busy: Boolean = false,
        val roundNumber: Int? = null,
        // Opaque contender ids for the pairing currently on screen - NOT labels, so exposing them
        // to Compose doesn't leak identity while judging; they only let the UI ask for a replay/save
        // of a slot that's already generated (below), the same way `entryId` does once revealed.
        val slot1Id: String? = null,
        val slot2Id: String? = null,
        val playingSlot: Int? = null,
        val auditionPaused: Boolean = false,
        val clipPositions: Map<String, Int> = emptyMap(),
        val clipElapsedSeconds: Map<String, Double> = emptyMap(),
        val clipDurations: Map<String, Double> = emptyMap(),
        val clipChunks: Map<String, Int> = emptyMap(),
        /** Whether the model behind each blind slot is currently flagged/downvoted (issue #113d).
         * A plain boolean, so a flag indicator never reveals WHICH model a slot is while judging. */
        val slot1Flagged: Boolean = false,
        val slot2Flagged: Boolean = false,
        /** Progress within the current round (issue #113b): X = this comparison, N = comparisons in
         * the round. Both null before a round is under way. Anonymous, so it is blind-safe. */
        val comparisonInRound: Int? = null,
        val completedComparisons: Int = 0,
        val totalRounds: Int = 0,
        val originalEstimate: TournamentEstimate? = null,
        val comparisonsInRound: Int? = null,
        val status: String? = null,
        val complete: Boolean = false,
        val revealedRanking: List<RevealedRankRow> = emptyList(),
        /** Model ids the user has favorited, mirrored so the results page can render its stars
         * reactively (issue #113c). Refreshed from the shared FavoritesStore on every change. */
        val favoriteModelIds: Set<String> = emptySet(),
        /** Models flagged/downvoted during THIS run, revealed for delete/export on the results page
         * (issue #113d). Empty until the tournament completes. */
        val flaggedReview: List<FlaggedReviewRow> = emptyList(),
        val disqualified: List<String> = emptyList(),
        val operationId: String? = null,
        val generation: Map<String, InferencePhase> = emptyMap(),
        val playback: Map<String, PlaybackPhase> = emptyMap(),
        val playbackId: String? = null,

    ) {
        val slot1Ready: Boolean get() = generation[slot1Id] == InferencePhase.READY
        val slot2Ready: Boolean get() = generation[slot2Id] == InferencePhase.READY
        val canPick: Boolean get() = running && !busy && slot1Ready && slot2Ready && !complete
    }

    data class ResultMetrics(val synthesisSeconds: Double, val audioSeconds: Double)

    data class TournamentEstimate(val listeningSeconds: Double, val preparationSeconds: Double?, val measuredEntries: Int, val entries: Int)

    data class UiState(
        val models: List<ModelDescriptor> = emptyList(),
        val text: String = "",
        val a: Selection = Selection(null, null),
        val b: Selection = Selection(null, null),
        val busy: Boolean = false,
        val status: String? = null,
        /** Which side is audibly playing right now, or null when nothing is. */
        val playing: Slot? = null,
        val resultA: ResultMetrics? = null,
        val resultB: ResultMetrics? = null,
        val clipPositions: Map<Slot, Double> = emptyMap(),
        val pausedClip: Slot? = null,
        val sampleLanguage: String? = null,
        val generation: Map<Slot, InferencePhase> = emptyMap(),
        val playback: Map<Slot, PlaybackPhase> = emptyMap(),
        val tournament: TournamentUiState = TournamentUiState(),
    ) {
        val unavailableTournamentEntries: Set<String>
            get() {
                val installed = models.associateBy { it.modelId }
                return tournament.roster.filter { entry ->
                    installed[entry.descriptor.modelId]?.voices?.none { it.id == entry.voiceId } != false
                }.map { it.id }.toSet()
            }

        val tournamentStartBlock: String?
            get() = when {
                busy -> "Wait for the A/B comparison to finish"
                unavailableTournamentEntries.isNotEmpty() -> "Remove unavailable voices"
                tournament.roster.size < 2 -> "Select at least 2 voices"
                text.isBlank() -> "Enter comparison text"
                else -> null
            }
    }

    private val mutableState = MutableStateFlow(initialState(initialText))
    val state: StateFlow<UiState> = mutableState.asStateFlow()

    @Volatile
    private var comparisonId = UUID.randomUUID()
    @Volatile
    private var playbackId = UUID.randomUUID()
    private var runJob: Job? = null
    private var playJob: Job? = null
    private var playbackVisible = true
    private var audition: Job? = null
    private var auditionSession: SpeechSession? = null

    internal val pickerPreview = VoicePickerPreview(graph, player, viewModelScope)

    private var bufferA: GeneratedAudio? = null
    private var bufferB: GeneratedAudio? = null
    private var sampleRateA = 0
    private var sampleRateB = 0

    // Tournament mode (issue #11) is split into its own [TournamentController] purely to stay under
    // detekt's TooManyFunctions ceiling on this class (CLAUDE.md rule 9 / never-nesting-driven size
    // rules) - it still drives the exact SAME [speechFor]/[playAudio] this class uses for A/B,
    // passed in by reference, so there is still only one generation path and one playback path.
    val tournamentController: TournamentController =
        TournamentController(
            scope = viewModelScope,
            generate = { model, voice, text, phase -> speechFor(model, voice, text, SynthesisOperation.TOURNAMENT, phase) },
            play = ::playAudio,
            setPlaybackPaused = { paused ->
                auditionSession?.let { if (paused) player.pause(it) else player.resume(it) }
            },
            createAudio = { newComparisonAudio() },
            trace = ::traceSpeech,
            save = ::saveAudio,
            currentText = { mutableState.value.text },
            currentState = { mutableState.value.tournament },
            update = { transform -> mutableState.update { it.copy(tournament = transform(it.tournament)) } },
            errorLog = graph.durableErrorLog,
            favorites = graph.favoritesStore,
            modelLabel = ::modelDisplayName,
            deleteModel = ::deleteModelFromDisk,
            estimate = ::tournamentEstimate,
        )

    // Look up a model's revealed display name for the flagged-review list (issue #113d). SSOT: the
    // catalog descriptor is the only source of a display name, never a literal here.
    internal val benchmarkRevision = graph.benchmarkHistory.revision

    internal fun hasOlderBenchmarks(models: List<ModelDescriptor>) =
        graph.benchmarkHistory.hasOlderHistory(models, graph.deviceName)

    internal fun pickerPerformance(models: List<ModelDescriptor>) = graph.benchmarkHistory.modelPerformance(models, graph.deviceName, graph.synthesisHistory)

    internal fun tournamentEstimate(roster: List<TournamentEntry>, text: String): TournamentEstimate? {
        if (roster.size < 2 || text.isBlank()) return null
        val words = WordCounter.count(text)
        val generation = roster.mapNotNull { entry ->
            val model = entry.descriptor
            if (entry.voiceId != model.defaultVoiceId) return@mapNotNull null
            val rtf = graph.benchmarkHistory.outcome(ModelBenchmark.key(model), graph.deviceName).currentRtf ?: return@mapNotNull null
            BenchmarkEta.estimateModelSeconds(words, 1.0 / rtf)
        }
        val clipSeconds = ListeningTimeEstimator.estimateSeconds(words, 1f)
        return TournamentEstimate(
            listeningSeconds = clipSeconds * 2 * (roster.size - 1),
            preparationSeconds = generation.takeIf { it.isNotEmpty() }?.sum(),
            measuredEntries = generation.size,
            entries = roster.size,
        )
    }

    internal fun pickerFavorites() = graph.favoritesStore.favoriteVoices().map { it.modelId to it.voiceId }.toSet()

    init {
        viewModelScope.launch { graph.catalog.revision.collect { refreshModels() } }
    }

    internal fun startTournament() {
        refreshModels()
        if (state.value.tournamentStartBlock == null) {
            pickerPreview.stop()
            tournamentController.start()
        }
    }

    private fun modelDisplayName(modelId: String): String =
        graph.catalog.list().firstOrNull { it.modelId == modelId }?.displayName ?: modelId

    // Delete a flagged model through the SAME path the Manage screen uses (issue #113d) -
    // [com.phonetts.core.registry.ModelManager.remove] unloads it if loaded, deletes its weights,
    // and clears its saved override - off the main thread, then re-reads the catalog so the pickers
    // and roster reflect the removal. Returns whether anything was actually removed.
    private suspend fun deleteModelFromDisk(modelId: String): Boolean {
        val removal =
            runCatching { withContext(Dispatchers.IO) { graph.modelManager.remove(modelId) } }
                .onFailure { e ->
                    val status = graph.durableErrorLog.persistFailure("compare", e, FailureContext.MANAGING_MODEL, modelId)
                    mutableState.update { it.copy(status = status) }
                }
                .getOrNull() ?: return false
        refreshModels()
        return removal.removedFromCatalog || removal.filesDeleted
    }

    // Seed the text field with a sensible non-blank default (issue: the tournament start button was
    // greyed out because the field started empty) - but only when the caller didn't already hand us
    // real text (MainActivity seeds this from the main reader's current text field, which wins when
    // non-blank). Reuses the benchmark's pangram rather than duplicating a phrase literal here (SSOT).
    private fun initialState(text: String): UiState {
        val models = graph.catalog.list()
        return UiState(
            models = models,
            text = text.ifBlank { BenchmarkViewModel.BENCH_PHRASE },
            a = defaultSelection(models.getOrNull(0)),
            // Default B to a second model when one is downloaded, so the two pickers don't start
            // identical; falls back to the same model (still comparable by voice) with only one.
            b = defaultSelection(models.getOrNull(1) ?: models.getOrNull(0)),
        )
    }

    private fun defaultSelection(descriptor: ModelDescriptor?): Selection =
        Selection(descriptor, descriptor?.defaultVoiceId)

    /**
     * Re-read the catalog so models (and their voices) downloaded or engine-discovered AFTER this
     * screen was first opened actually appear in the pickers and the tournament roster builder
     * (bug: Compare showed a one-time snapshot taken at construction and never refreshed, unlike the
     * main reader which re-reads on every entry). Called on screen (re)entry. Keeps the current A/B
     * picks when their models still exist; re-seeds a default only when a pick's model is gone or was
     * never made.
     */
    fun refreshModels() {
        val models = graph.catalog.list()
        mutableState.update { current ->
            val byId = models.associateBy { it.modelId }
            val tournament = current.tournament
            val roster = if (tournament.running || tournament.complete) tournament.roster else tournament.roster.map { entry ->
                byId[entry.descriptor.modelId]?.let { entry.copy(descriptor = it) } ?: entry
            }
            current.copy(
                models = models,
                tournament = tournament.copy(roster = roster),
                a = reconcile(current.a, models) ?: defaultSelection(models.getOrNull(0)),
                b = reconcile(current.b, models) ?: defaultSelection(models.getOrNull(1) ?: models.getOrNull(0)),
            )
        }
    }

    // Keeps [selection] if its model is still installed (matched by modelId, refreshed to the new
    // descriptor instance); returns null when the model is gone or was never picked, so the caller
    // seeds a fresh default instead of leaving a dangling reference.
    private fun reconcile(
        selection: Selection,
        models: List<ModelDescriptor>,
    ): Selection? {
        val modelId = selection.descriptor?.modelId ?: return null
        val current = models.firstOrNull { it.modelId == modelId } ?: return null
        return Selection(current, selection.voiceId?.takeIf { id -> current.voices.any { it.id == id } } ?: current.defaultVoiceId)
    }

    fun setText(text: String) {
        val current = state.value
        if (current.busy || current.tournament.running || current.text == text) return
        stopPlayback()
        releaseBuffers()
        mutableState.update { it.copy(text = text, generation = emptyMap()) }
    }

    internal fun selectSampleLanguage(language: String?) {
        if (!state.value.tournament.running) mutableState.update { it.copy(sampleLanguage = language) }
    }

    internal fun comparisonWorkload(state: UiState): Double? {
        val clipSeconds = ListeningTimeEstimator.estimateSeconds(WordCounter.count(state.text), 1f)
        val pending = listOf(state.a to state.resultA, state.b to state.resultB)
            .filter { it.second == null }.map { it.first }.distinct()
        val estimates = pending.map { selection ->
            val model = selection.descriptor ?: return null
            if (selection.voiceId != model.defaultVoiceId) return null
            val measured = graph.benchmarkHistory.currentMeasurement(ModelBenchmark.key(model), graph.deviceName) ?: return null
            val rtf = measured.realTimeFactor.takeIf { it > 0.0 && it.isFinite() } ?: return null
            clipSeconds * rtf + (measured.test?.modelLoadSeconds ?: 0.0)
        }
        return estimates.sum()
    }

    internal fun togglePickerPreview(modelId: String, voiceId: String) {
        if (state.value.tournament.running || state.value.busy) return
        val model = graph.catalog.get(modelId) ?: return
        stopPlayback()
        pickerPreview.toggle(model, voiceId)
    }

    internal fun selectComparisonVoice(slot: Slot, modelId: String, voiceId: String) {
        val model = graph.catalog.get(modelId) ?: return
        if (model.voices.none { it.id == voiceId } || state.value.busy || state.value.tournament.running) return
        stopPlayback()
        mutableState.update {
            val selection = Selection(model, voiceId)
            when (slot) {
                Slot.A -> it.copy(a = selection, resultA = null, generation = it.generation - slot, playback = it.playback - slot, clipPositions = it.clipPositions - slot)
                Slot.B -> it.copy(b = selection, resultB = null, generation = it.generation - slot, playback = it.playback - slot, clipPositions = it.clipPositions - slot)
            }
        }
    }

    internal fun swapComparisonVoices() {
        val current = state.value
        if (current.busy || current.tournament.running) return
        stopPlayback()
        val previousA = bufferA
        bufferA = bufferB
        bufferB = previousA
        val previousRateA = sampleRateA
        sampleRateA = sampleRateB
        sampleRateB = previousRateA
        mutableState.update {
            it.copy(
                a = it.b,
                b = it.a,
                resultA = it.resultB,
                resultB = it.resultA,
                generation = it.generation.mapKeys { (slot, _) -> if (slot == Slot.A) Slot.B else Slot.A },
                playback = emptyMap(),
                clipPositions = it.clipPositions.mapKeys { (slot, _) -> if (slot == Slot.A) Slot.B else Slot.A },
                pausedClip = null,
            )
        }
    }

    /** Prepare two clips for manual, interruptible listening. */
    fun runComparison() {
        val s = mutableState.value
        val descriptorA = s.a.descriptor ?: return
        val descriptorB = s.b.descriptor ?: return
        if (s.text.isBlank() || s.tournament.running || s.busy) return
        val voiceA = s.a.voiceId ?: descriptorA.defaultVoiceId
        val voiceB = s.b.voiceId ?: descriptorB.defaultVoiceId

        pickerPreview.stop()
        stop()
        val id = comparisonId
        discardInvalidBuffers(s)
        mutableState.update { it.copy(busy = true, status = null, playback = emptyMap()) }
        runJob = viewModelScope.launch {
            val readyA = s.resultA != null && bufferA != null || renderSlot(id, Slot.A, descriptorA, voiceA, s.text)
            if (readyA && bufferB == null && descriptorA == descriptorB && voiceA == voiceB) {
                traceSpeech("cache hit comparison slot=B")
                bufferB = bufferA
                sampleRateB = sampleRateA
                updateComparison(id) {
                    it.copy(resultB = it.resultA, generation = it.generation + (Slot.B to InferencePhase.READY))
                }
            } else if (s.resultB == null || bufferB == null) {
                renderSlot(id, Slot.B, descriptorB, voiceB, s.text)
            }
            updateComparison(id) {
                it.copy(busy = false, status = it.status ?: "Comparison complete")
            }
        }
    }

    private suspend fun newComparisonAudio(): GeneratedAudio {
        var opened: GeneratedAudio? = null
        return try {
            withContext(Dispatchers.IO) {
                GeneratedAudio(ChunkSpill(graph.newSpillFile(), 0)).also { opened = it }
            }
        } catch (cancelled: CancellationException) {
            opened?.close()
            throw cancelled
        }
    }

    private suspend fun renderSlot(
        id: UUID,
        slot: Slot,
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
    ): Boolean {
        val audio = try {
            newComparisonAudio()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            reportComparisonFailure(id, slot, descriptor, voiceId, failure)
            return false
        }
        var retained = false
        var started = System.nanoTime()
        var sawLoad = false
        try {
            withContext(Dispatchers.IO) {
                speechFor(descriptor, voiceId, text, SynthesisOperation.COMPARISON) { phase ->
                    if (phase == InferencePhase.LOADING) sawLoad = true
                    if (phase == InferencePhase.LOADING || (phase == InferencePhase.GENERATING && !sawLoad)) {
                        started = System.nanoTime()
                    }
                    if (phase != InferencePhase.READY) {
                        updateComparison(id) { it.copy(generation = it.generation + (slot to phase)) }
                    }
                }.requireSpeechPcm().collect(audio::append)
            }
            currentCoroutineContext().ensureActive()
            audio.markComplete()
            val result = resultMetrics(audio, descriptor.sampleRate, started)
            when (slot) {
                Slot.A -> {
                    bufferA = audio
                    sampleRateA = descriptor.sampleRate
                    updateComparison(id) { it.copy(resultA = result, generation = it.generation + (slot to InferencePhase.READY)) }
                }
                Slot.B -> {
                    bufferB = audio
                    sampleRateB = descriptor.sampleRate
                    updateComparison(id) { it.copy(resultB = result, generation = it.generation + (slot to InferencePhase.READY)) }
                }
            }
            retained = true
            return true
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            reportComparisonFailure(id, slot, descriptor, voiceId, failure)
            return false
        } finally {
            if (!retained) audio.close()
        }
    }

    private suspend fun reportComparisonFailure(
        id: UUID, slot: Slot, descriptor: ModelDescriptor, voiceId: String, failure: Throwable,
    ) {
        val status = graph.durableErrorLog.persistFailure(
            "compare", failure, FailureContext.GENERATING, "${descriptor.displayName} (${descriptor.modelId}), voice=$voiceId",
        )
        updateComparison(id) { it.copy(status = status, generation = it.generation + (slot to InferencePhase.FAILED)) }
    }

    private fun updateComparison(id: UUID, change: (UiState) -> UiState) {
        mutableState.update { if (comparisonId == id) change(it) else it }
    }

    private fun resultMetrics(audio: GeneratedAudio, sampleRate: Int, started: Long): ResultMetrics =
        ResultMetrics(
            synthesisSeconds = (System.nanoTime() - started) / 1_000_000_000.0,
            audioSeconds = audio.sampleCountUpTo(audio.count.value).toDouble() / sampleRate,
        )

    private fun speechFor(
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
        operation: SynthesisOperation,
        onPhase: (InferencePhase) -> Unit = {},
    ): Flow<FloatArray> {
        val params = SynthesisParams(descriptor.parameters.associate { it.id to it.default })
        return graph.engineManager.synthesize(descriptor, voiceId, text, params, onPhase, operation).flowOn(Dispatchers.IO)
    }

    private suspend fun playBuffer(slot: Slot) {
        val audio = bufferFor(slot) ?: return
        val rate = if (slot == Slot.A) sampleRateA else sampleRateB
        val id = UUID.randomUUID()
        playbackId = id
        mutableState.update { it.copy(playing = null, playback = it.playback.cancelActive()) }
        val total = audio.sampleCountUpTo(audio.count.value)
        if (total <= 0L) return
        val duration = total.toDouble() / rate
        val seek = (state.value.clipPositions.getOrDefault(slot, 0.0) * rate).toLong().coerceIn(0L, total - 1)
        val index = audio.chunkIndexAt(seek)
        val trim = (seek - audio.sampleCountUpTo(index)).toInt()
        playClip(audio, rate, "comparison $slot", index, trim, null, { frames ->
            updateClipPosition(id, slot, (seek + frames).toDouble() / rate)
        }) { phase, error ->
            val status = error?.let { graph.durableErrorLog.recordFailure("compare", it, FailureContext.PLAYING) }
            mutableState.update {
                if (playbackId != id) it else it.copy(
                    playing = slot.takeIf { phase == PlaybackPhase.PLAYING },
                    pausedClip = null,
                    clipPositions = if (phase == PlaybackPhase.COMPLETED) it.clipPositions + (slot to duration) else it.clipPositions,
                    playback = it.playback + (slot to phase),
                    status = status ?: it.status,
                )
            }
        }
    }

    private fun updateClipPosition(id: UUID, slot: Slot, position: Double) {
        mutableState.update {
            if (playbackId != id) it else it.copy(clipPositions = it.clipPositions + (slot to position))
        }
    }

    private suspend fun playAudio(
        audio: GeneratedAudio,
        rate: Int,
        subject: String = "comparison",
        fromIndex: Int = 0,
        onPosition: ((Int) -> Unit)? = null,
        onPhase: (PlaybackPhase, Throwable?) -> Unit = { _, _ -> },
    ) = playClip(audio, rate, subject, fromIndex, 0, onPosition, null, onPhase)

    private suspend fun playClip(
        audio: GeneratedAudio, rate: Int, subject: String, fromIndex: Int, trimFirst: Int,
        onPosition: ((Int) -> Unit)?, onFrames: ((Long) -> Unit)?,
        onPhase: (PlaybackPhase, Throwable?) -> Unit,
    ) = coroutineScope {
        if (!playbackVisible) {
            onPhase(PlaybackPhase.CANCELLED, null)
            return@coroutineScope
        }
        val session = SpeechSession(this, Dispatchers.IO, rate, audio, ownsAudio = false)
        val playback = launch(start = CoroutineStart.UNDISPATCHED) {
            auditionSession = session
            val progress = onPosition?.let { observer ->
                launch { session.state.collect { observer(it.currentSentence) } }
            }
            val clock = onFrames?.let { observer ->
                launch {
                    while (isActive) {
                        player.playbackHead(session)?.let { observer(it.playedFrames) }
                        delay(150)
                    }
                }
            }
            val sink = if (trimFirst == 0) player.sink else FirstChunkOffset(player.sink, trimFirst)
            try {
                player.play(session, sink, fromIndex = fromIndex, subject = subject, onPlayback = onPhase)
                session.awaitPlaybackCompletion()
            } finally {
                progress?.cancel()
                clock?.cancel()
                if (auditionSession === session) auditionSession = null
                player.stop(session)
                session.close()
            }
        }
        audition = playback
        try {
            playback.join()
        } finally {
            if (audition === playback) audition = null
        }
    }

    /** Replay A's already-generated buffer, without regenerating. No-op before a comparison has run. */
    fun replayA() = replay(Slot.A)

    /** Replay B's already-generated buffer, without regenerating. No-op before a comparison has run. */
    fun replayB() = replay(Slot.B)

    internal fun toggleClip(slot: Slot) {
        val state = state.value
        val session = auditionSession
        if (state.playing == slot && session != null) {
            if (state.pausedClip == slot) player.resume(session) else player.pause(session)
            mutableState.update { it.copy(pausedClip = slot.takeUnless { state.pausedClip == slot }) }
        } else playFromPosition(slot)
    }

    internal fun seekClip(slot: Slot, seconds: Double) {
        if (bufferFor(slot) == null) return
        val active = state.value.playing == slot
        val paused = state.value.pausedClip == slot
        if (active) stopPlayback()
        mutableState.update { it.copy(clipPositions = it.clipPositions + (slot to seconds)) }
        if (active && !paused) playFromPosition(slot)
    }

    internal fun replay(slot: Slot) {
        stopPlayback()
        mutableState.update { it.copy(clipPositions = it.clipPositions + (slot to 0.0)) }
        playFromPosition(slot)
    }

    private fun playFromPosition(slot: Slot) {
        if (bufferFor(slot) == null || state.value.tournament.running) return
        pickerPreview.stop()
        stopPlayback()
        mutableState.update {
            val duration = (if (slot == Slot.A) it.resultA else it.resultB)?.audioSeconds ?: 0.0
            if (it.clipPositions.getOrDefault(slot, 0.0) < duration) it
            else it.copy(clipPositions = it.clipPositions + (slot to 0.0))
        }
        traceSpeech("cache hit comparison slot=$slot")
        playJob = viewModelScope.launch { playBuffer(slot) }
    }

    private fun bufferFor(slot: Slot): GeneratedAudio? = if (slot == Slot.A) bufferA else bufferB

    /** Save A's already-generated buffer to [output] as WAV. No-op (closes [output]) before A has
     * a result. Same one-generation-path buffer replayA() plays - never re-synthesized to save. */
    fun saveA(output: OutputStream) = save(Slot.A, output)

    /** Save B's already-generated buffer to [output] as WAV. No-op (closes [output]) before B has
     * a result. Same one-generation-path buffer replayB() plays - never re-synthesized to save. */
    fun saveB(output: OutputStream) = save(Slot.B, output)

    private fun save(
        slot: Slot,
        output: OutputStream,
    ) {
        val audio = bufferFor(slot)
        if (audio == null) {
            runCatching { output.close() }
            return
        }
        val rate = if (slot == Slot.A) sampleRateA else sampleRateB
        val label = if (slot == Slot.A) "A" else "B"
        viewModelScope.launch {
            val ok = saveAudio(audio, rate, output)
            if (ok) mutableState.update { it.copy(status = "Saved $label") }
        }
    }

    // Shared by A/B save AND tournament-entry save (below): encodes the already-generated buffer
    // with the app's reference WavEncoder - the SAME export path TtsViewModel.export/sampleAllModels
    // use (spec: reuse the one save-to-file path, never invent a second one) - off Main.
    private suspend fun saveAudio(
        audio: GeneratedAudio,
        rate: Int,
        output: OutputStream,
    ): Boolean =
        runCatching {
            output.use {
                withContext(Dispatchers.IO) {
                    val rendered = flow {
                        for (index in 0 until audio.count.value) emit(audio.chunkAt(index))
                    }
                    wavEncoder().encode(rendered, rate, it)
                }
            }
        }.onFailure { e ->
            val status = graph.durableErrorLog.persistFailure("compare", e, FailureContext.EXPORTING)
            mutableState.update { it.copy(status = status) }
        }
            .isSuccess

    // The app's already-configured WAV encoder (app-writable scratch dir - see ExportFormats kdoc
    // for why constructing a bare WavEncoder() here would break on Android) rather than a second one.
    private fun wavEncoder() = graph.exportFormats.first { it.format.id == WavEncoder.FORMAT.id }

    /** Stop whatever is generating/playing right now. */
    fun stop() {
        comparisonId = UUID.randomUUID()
        runJob?.cancel()
        stopPlayback()
        mutableState.update {
            it.copy(busy = false, generation = it.generation.mapValues { (_, phase) ->
                when (phase) {
                    InferencePhase.QUEUED, InferencePhase.LOADING, InferencePhase.GENERATING -> InferencePhase.CANCELLED
                    else -> phase
                }
            })
        }
    }

    fun setPlaybackVisible(visible: Boolean) {
        playbackVisible = visible
        if (!visible) {
            pickerPreview.stop()
            stop()
            tournamentController.stopAudition()
        }
    }

    fun stopPlayback() {
        playbackId = UUID.randomUUID()
        playJob?.cancel()
        playJob = null
        audition?.cancel()
        mutableState.update {
            it.copy(playing = null, pausedClip = null, playback = it.playback.cancelActive(), tournament = it.tournament.copy(playingSlot = null))
        }
    }

    private fun discardInvalidBuffers(state: UiState) {
        val discard = buildSet {
            if (state.resultA == null) bufferA?.let(::add)
            if (state.resultB == null) bufferB?.let(::add)
        }
        if (state.resultA == null) bufferA = null
        if (state.resultB == null) bufferB = null
        discard.filter { it !== bufferA && it !== bufferB }.forEach(GeneratedAudio::close)
    }

    // Release both sides' buffers before starting a fresh run (keeps memory bounded - a repeated A/B
    // session never accumulates more than the current pair, spec: bound memory for generated audio).
    private fun releaseBuffers(previous: Job? = null) {
        val audio = listOfNotNull(bufferA, bufferB).distinct()
        if (previous == null) audio.forEach(GeneratedAudio::close)
        else previous.invokeOnCompletion { audio.forEach(GeneratedAudio::close) }
        bufferA = null
        bufferB = null
        mutableState.update { it.copy(resultA = null, resultB = null, clipPositions = emptyMap()) }
    }

    override fun onCleared() {
        pickerPreview.stop()
        stopPlayback()
        releaseBuffers(runJob)
        tournamentController.stop()
        super.onCleared()
    }
}


internal fun <K> Map<K, PlaybackPhase>.cancelActive(): Map<K, PlaybackPhase> = mapValues { (_, phase) ->
    when (phase) {
        PlaybackPhase.QUEUED, PlaybackPhase.PLAYING -> PlaybackPhase.CANCELLED
        else -> phase
    }
}


private class FirstChunkOffset(private val sink: AudioSink, private val firstOffset: Int) : AudioSink by sink {
    private var first = true
    override fun onChunk(samples: FloatArray) {
        val from = if (first) firstOffset else 0
        first = false
        sink.onChunk(if (from == 0) samples else samples.copyOfRange(from, samples.size))
    }
}

private fun GeneratedAudio.chunkIndexAt(sample: Long): Int {
    var low = 0
    var high = count.value - 1
    while (low < high) {
        val middle = (low + high) / 2
        if (sampleCountUpTo(middle + 1) <= sample) low = middle + 1 else high = middle
    }
    return low
}
