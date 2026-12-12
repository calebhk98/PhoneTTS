package com.phonetts.app.compare

import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.diagnostics.recordFailure
import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.audio.requireSpeechPcm
import com.phonetts.core.compare.Contender
import com.phonetts.core.compare.Tournament
import com.phonetts.core.compare.mergeUnique
import com.phonetts.core.compare.prefetchAhead
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.PlaybackPhase
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.FavoritesStore
import java.io.OutputStream
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val CLIP_CHUNKS_PER_SECOND = 4

/** Look-ahead prefetch bounds (issue #112). Always keep at least the immediate next entry generating
 * ([MIN_PREFETCH_AHEAD]); never run more than [MAX_PREFETCH_AHEAD] ahead of the current pairing, so
 * memory and the single serialized engine (spec rule 6) stay bounded even for a large fast field. */
private const val MIN_PREFETCH_AHEAD = 1
private const val MAX_PREFETCH_AHEAD = 6

/** Fallback per-entry generation estimate (seconds) used only until the first real measurement, so
 * the look-ahead has a cost to reason about on the very first prefetch decision (issue #112). */
private const val DEFAULT_GEN_ESTIMATE_SECONDS = 4.0

/** Entries' worth of generation time to seed the bank with when a tournament starts, so the first
 * pairing (both slots) and a little beyond are generated AHEAD instead of on-demand. Without this the
 * bank starts empty and only [MIN_PREFETCH_AHEAD] (1) entry prefetches, so the user waits on the very
 * first pairing's second slot - exactly the "should generate ahead of time" complaint (issue #112).
 * The seed is spent down as entries generate, so a slow field still converges to the banked-time model. */
private const val INITIAL_PREFETCH_CREDIT_ENTRIES = 3

/** How many recent generation times feed the rolling "typical generation seconds" estimate. */
private const val GEN_LOG_WINDOW = 8

/**
 * Tournament / bracket mode (issue #11): drives a [Tournament] over a roster of model+voice picks,
 * generating and playing each pairing's two contenders through the SAME [generate]/[play] functions
 * [CompareViewModel] uses for A/B (passed in by reference - one generation path, one playback path,
 * spec rule 3), and remembering each entry's generated audio + measured real-time factor so an entry
 * that wins several rounds is synthesized exactly once, never re-measured on a repeat run.
 *
 * Split out of [CompareViewModel] itself purely to stay under detekt's TooManyFunctions ceiling on
 * that class (CLAUDE.md rule 9) - the roster/bracket/audio-cache state below is a cohesive unit of
 * its own regardless. [CompareViewModel] exposes this as a public `val` the screen calls directly.
 *
 * BLINDING is structural, not a screen-code convention: [update]/[currentState] only ever carry
 * [CompareViewModel.TournamentUiState], which never contains a [CompareViewModel.TournamentEntry] or
 * [ModelDescriptor] while a match is in progress - only the anonymized slot numbers 1/2. Identities
 * resurface only in [CompareViewModel.RevealedRankRow], once the bracket completes.
 */
class TournamentController(
    private val scope: CoroutineScope,
    private val generate: suspend (ModelDescriptor, String, String, (InferencePhase) -> Unit) -> Flow<FloatArray>,
    private val play: suspend (GeneratedAudio, Int, String, Int, (Int) -> Unit, (PlaybackPhase, Throwable?) -> Unit) -> Unit,
    private val save: suspend (GeneratedAudio, Int, OutputStream) -> Boolean,
    private val currentText: () -> String,
    private val currentState: () -> CompareViewModel.TournamentUiState,
    private val update: ((CompareViewModel.TournamentUiState) -> CompareViewModel.TournamentUiState) -> Unit,
    private val errorLog: DurableErrorLog,
    private val favorites: FavoritesStore,
    private val modelLabel: (String) -> String,
    private val deleteModel: suspend (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createAudio: suspend () -> GeneratedAudio = { GeneratedAudio() },
    private val trace: (String) -> Unit = {},
    private val setPlaybackPaused: (Boolean) -> Unit = {},
    private val estimate: (List<CompareViewModel.TournamentEntry>, String) -> CompareViewModel.TournamentEstimate? = { _, _ -> null },
) {
    private var entrySeq = 0
    private var job: Job? = null
    private var bracket: Tournament<CompareViewModel.TournamentEntry>? = null
    private var runScope: CoroutineScope? = null
    private var runText = ""
    val errors = errorLog.changes
    private val entryAudio = mutableMapOf<String, GeneratedAudio>()
    private val entrySampleRate = mutableMapOf<String, Int>()
    private val entryRtf = mutableMapOf<String, Double>()

    // Which contender is shown as Slot 1 vs Slot 2 for the pairing on screen. Re-decided EVERY
    // pairing by [random] (issue #113a) so a model can't be recognized by always sitting in the same
    // slot; also the mapping [pickWinner]/[flagSlot] resolve a tapped slot back to a contender by.
    private var slot1: Contender<CompareViewModel.TournamentEntry>? = null
    private var slot2: Contender<CompareViewModel.TournamentEntry>? = null

    // --- Look-ahead prefetch (issue #112) --------------------------------------------------------
    // ONE lock serializes every generate() call (foreground pairing generation AND the background
    // prefetch pump), so only one engine is ever loaded at a time (spec rule 6) even though audio is
    // produced ahead of playback. Playback itself needs no engine, so it overlaps prefetch freely.
    private val generationLock = Mutex()
    private var prefetchJob: Job? = null
    private var replayJob: Job? = null
    private val auditionLock = Mutex()
    private var prefetchOrder: List<String> = emptyList()

    // Spare ("banked") seconds available for prefetching: credited as the user listens/replays,
    // spent as upcoming entries are generated ahead (see [prefetchAhead]).
    private var bankedSeconds = 0.0
    private var lastGenerationSeconds = 0.0
    private val generationSecondsLog = mutableListOf<Double>()
    private val entryAudioSeconds = mutableMapOf<String, Double>()

    // Entries already shown in a pairing - the look-ahead only counts entries generated but NOT yet
    // reached as "ahead" inventory, so it keeps generating past what the user has already seen.
    private val presentedEntries = mutableSetOf<String>()

    // Round progress uses the current bracket size after disqualifications and byes.
    private var currentRoundNum = 0
    private var comparisonInRound = 0

    // Models the user flagged/downvoted during THIS run (issue #113d), for the results-page review.
    private val flaggedThisRun = mutableSetOf<String>()

    // Entries known to fail generation this run (issue: "auto-fail a failing voice") - once an id
    // lands here, every later pairing it would appear in short-circuits straight to auto-advancing
    // its opponent instead of retrying (and re-logging) the same failure.
    private val failedEntries = mutableSetOf<String>()

    /** Roster de-dup key shared by [addEntry]/[addAllModels]: same model + same voice = same pick. */
    private val rosterKey: (CompareViewModel.TournamentEntry) -> Pair<String, String> =
        { it.descriptor.modelId to it.voiceId }

    /**
     * Add a model+voice pick to the bracket roster, skipping it if that exact model+voice is already
     * present (issue #92: duplicate roster entries) - de-duping the existing roster too, in case it
     * accumulated duplicates before this rule existed. No-op once a tournament is already running.
     */
    fun addEntry(
        descriptor: ModelDescriptor,
        voiceId: String,
    ) {
        addEntries(listOf(descriptor to voiceId))
    }

    internal fun addEntries(voices: List<Pair<ModelDescriptor, String>>) {
        if (currentState().running) return
        val additions = voices.mapNotNull { (model, voiceId) ->
            if (model.voices.none { it.id == voiceId }) null
            else CompareViewModel.TournamentEntry("entry-${entrySeq++}", model, voiceId)
        }
        update { it.copy(roster = mergeIntoRoster(it.roster, additions)) }
    }

    internal fun toggleEntry(model: ModelDescriptor, voiceId: String) {
        val entry = currentState().roster.find { rosterKey(it) == (model.modelId to voiceId) }
        if (entry == null) addEntry(model, voiceId) else removeEntry(entry.id)
    }

    /** Remove a roster entry (before the tournament has started). */
    fun removeEntry(id: String) {
        if (currentState().running) return
        update { it.copy(roster = it.roster.filterNot { entry -> entry.id == id }) }
    }

    /**
     * Add every installed model (each with its default voice) to the roster in one tap, skipping any
     * model+voice pair already present - so building a full-field tournament doesn't mean adding each
     * model one at a time (issue: "the tournament requires me to select all of them"; you can still
     * curate a subset with Add/Remove). No-op while a tournament is running.
     */
    fun addAllModels(models: List<ModelDescriptor>) {
        addEntries(models.map { it to it.defaultVoiceId })
    }

    // Shared by addEntry/addAllModels (issue #92): re-dedupes the CURRENT roster against itself
    // first (collapses any duplicate that slipped in before this rule existed), then appends only
    // the genuinely-new [additions] - see core's mergeUnique kdoc for the two-pass rationale.
    private fun mergeIntoRoster(
        current: List<CompareViewModel.TournamentEntry>,
        additions: List<CompareViewModel.TournamentEntry>,
    ): List<CompareViewModel.TournamentEntry> {
        val deduped = mergeUnique(emptyList(), current, rosterKey)
        return mergeUnique(deduped, additions, rosterKey)
    }

    /**
     * Start a single-elimination bracket over the current roster (needs at least 2 entries and
     * non-blank text). The roster is shuffled here - in `:app`, never in the deterministic `:core`
     * [Tournament] engine itself - purely so the pairing order isn't predictable from the order
     * entries were added; that shuffle is the ONLY source of unpredictability, the bracket
     * progression stays fully deterministic once seeded (see [Tournament]'s docs).
     */
    fun start() {
        val state = currentState()
        if (state.roster.size < 2 || currentText().isBlank() || state.running || state.complete) return

        stop()
        runScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        runText = currentText()
        // Seed the look-ahead bank (releaseAudio just zeroed it) so the FIRST pairing generates ahead
        // instead of on-demand: with an empty bank only one entry prefetches, leaving the user waiting
        // on slot 2. A few entries' worth of credit lets both first slots (and a little more) be ready
        // before judging starts; it is spent down as entries generate (issue #112).
        bankedSeconds = INITIAL_PREFETCH_CREDIT_ENTRIES * DEFAULT_GEN_ESTIMATE_SECONDS
        // Shuffle once for the bracket order, and reuse that same order as the prefetch/generation
        // order (issue #112: "randomize the model order, then generate ahead") - every entry is
        // needed for at least one pairing, so generating in bracket order never wastes work.
        val shuffled = state.roster.shuffled(random)
        bracket = Tournament(shuffled.map { Contender(it.id, it) })
        prefetchOrder = shuffled.map { it.id }
        currentRoundNum = 0
        comparisonInRound = 0
        flaggedThisRun.clear()
        update {
            it.copy(
                running = true,
                totalRounds = tournamentRoundCount(shuffled.size),
                originalEstimate = estimate(state.roster, runText),
                complete = false,
                revealedRanking = emptyList(),
                favoriteModelIds = favorites.favoriteModels().toSet(),
                flaggedReview = emptyList(),
                operationId = UUID.randomUUID().toString(),
                status = "Starting tournament…",
            )
        }
        job = runScope?.launch { advance() }
    }

    /** The user's pick for the pairing currently on screen: Slot 1 or Slot 2. Which contender each
     * slot maps to is the per-pairing randomized mapping ([slot1]/[slot2], issue #113a). */
    fun pickWinner(slot: Int) {
        val bracket = this.bracket ?: return
        val winner = (if (slot == 1) slot1 else slot2) ?: return
        if (!currentState().canPick) return
        bracket.recordWinner(winner.id)
        stopAudition()
        job?.cancel()
        update { it.copy(busy = true, playingSlot = null, completedComparisons = it.completedComparisons + 1) }
        job = runScope?.launch { advance() }
    }

    /** Abandon the current tournament run - releases generated audio and returns to roster editing. */
    fun stop() {
        val previousRun = runScope?.coroutineContext?.get(Job)
        runScope?.cancel()
        runScope = null
        job = null
        prefetchJob = null
        stopAudition()
        releaseAudio(previousRun)
        bracket = null
        slot1 = null
        slot2 = null
        runText = ""
        prefetchOrder = emptyList()
        flaggedThisRun.clear()
        currentRoundNum = 0
        comparisonInRound = 0
        update { CompareViewModel.TournamentUiState(roster = it.roster) }
    }

    /** Release every cached entry's generated audio, reset the look-ahead scheduler, and forget any
     * recorded generation failures. Safe to call repeatedly / when nothing is cached. */
    private fun releaseAudio(previousRun: Job?) {
        val oldAudio = entryAudio.values.toList()
        if (previousRun == null) oldAudio.forEach(GeneratedAudio::close)
        else previousRun.invokeOnCompletion { oldAudio.forEach(GeneratedAudio::close) }
        entryAudio.clear()
        entrySampleRate.clear()
        entryRtf.clear()
        entryAudioSeconds.clear()
        generationSecondsLog.clear()
        presentedEntries.clear()
        bankedSeconds = 0.0
        lastGenerationSeconds = 0.0
        failedEntries.clear()
    }

    /**
     * Replay an already-generated entry's cached audio without re-synthesizing - usable for the
     * current match's ready slot(s) (via [CompareViewModel.TournamentUiState.slot1Id]/`slot2Id`) or,
     * once a tournament completes, any revealed [CompareViewModel.RevealedRankRow.entryId]. No-op if
     * nothing is cached yet for [entryId] (e.g. it's the failing side of an auto-advanced pairing).
     */
    fun replayEntry(entryId: String) = startAudition(entryId, 0)

    fun toggleAudition(entryId: String) {
        val state = currentState()
        val slot = activeSlot(entryId) ?: return
        if (slot == state.playingSlot) {
            val paused = !state.auditionPaused
            setPlaybackPaused(paused)
            update { it.copy(auditionPaused = paused) }
        } else {
            startAudition(entryId, state.clipPositions[entryId] ?: 0)
        }
    }

    fun seekAudition(entryId: String, chunk: Int) {
        val audio = entryAudio[entryId] ?: return
        val slot = activeSlot(entryId) ?: return
        val target = chunk.coerceIn(0, (audio.count.value - 1).coerceAtLeast(0))
        updateAuditionPosition(entryId, target)
        if (currentState().playingSlot == slot) startAudition(entryId, target)
    }

    private fun startAudition(entryId: String, fromIndex: Int) {
        val audio = entryAudio[entryId] ?: return
        val state = currentState()
        if (!state.complete && activeSlot(entryId) == null) return
        val target = if (fromIndex in 0 until audio.count.value) fromIndex else 0
        bankedSeconds += entryAudioSeconds[entryId] ?: 0.0
        schedulePrefetch()
        stopAudition()
        updateAuditionPosition(entryId, target)
        replayJob = runScope?.launch { auditionLock.withLock { playSlot(activeSlot(entryId), entryId, target) } }
    }

    fun stopAudition() {
        replayJob?.cancel()
        replayJob = null
        update { it.copy(playbackId = null, playingSlot = null, auditionPaused = false, playback = it.playback.cancelActive()) }
    }

    private fun updateAuditionPosition(entryId: String, chunk: Int) {
        val audio = entryAudio[entryId] ?: return
        val rate = entrySampleRate.getValue(entryId)
        update {
            it.copy(
                clipPositions = it.clipPositions + (entryId to chunk),
                clipElapsedSeconds = it.clipElapsedSeconds + (entryId to audio.sampleCountUpTo(chunk).toDouble() / rate),
            )
        }
    }

    private fun activeSlot(entryId: String): Int? =
        when (entryId) {
            currentState().slot1Id -> 1
            currentState().slot2Id -> 2
            else -> null
        }

    /**
     * Save an already-generated entry's cached audio to [output] as WAV, through the SAME encoder
     * [CompareViewModel.saveA]/`saveB` use - one save-to-file path, never a second one. No-op
     * (closes [output]) if nothing is cached yet for [entryId].
     */
    fun saveEntry(
        entryId: String,
        output: OutputStream,
    ) {
        val audio = entryAudio[entryId]
        val activeRun = runScope
        if (audio == null || activeRun == null) {
            runCatching { output.close() }
            return
        }
        val rate = entrySampleRate.getValue(entryId)
        activeRun.launch(start = CoroutineStart.UNDISPATCHED) {
            val ok = save(audio, rate, output)
            if (ok) update { it.copy(status = "Saved") }
        }
    }

    // Fetch the bracket's next pairing (blind - only slot numbers/ids, never labels, ever reach
    // [update]), pick a fresh random Slot 1/Slot 2 side mapping (issue #113a) and advance the
    // within-round comparison counter (issue #113b), then hand off to [presentPairing]. When the
    // bracket has no more pairings, reveal the ranking.
    private suspend fun advance() {
        val bracket = this.bracket ?: return
        while (true) {
            currentCoroutineContext().ensureActive()
            val pairing = bracket.nextPairing() ?: break
            val swap = random.nextBoolean()
            val first = if (swap) pairing.b else pairing.a
            val second = if (swap) pairing.a else pairing.b
            slot1 = first
            slot2 = second
            if (pairing.round != currentRoundNum) {
                currentRoundNum = pairing.round
                comparisonInRound = 0
            }
            comparisonInRound++
            if (presentPairing(bracket, first, second, pairing.round)) return
        }
        val finalist = bracket.finalist()
        // After a double disqualification an untested bye can be the last contender.
        if (finalist != null && !ensureGenerated(finalist.payload)) bracket.disqualifyFinalist(finalist.id)
        finish(bracket)
    }

    // Prepare both clips independently of audition. Cache hits from the prefetch pump are immediate.
    // Wait for
    // [pickWinner] - UNLESS one (or both) sides failed to generate, in which case the working side is
    // auto-advanced without a pick (issue: "auto-fail a failing voice") so one bad voice never blocks
    // the whole bracket. Only anonymized slot numbers/ids/flags ever reach [update], never a label.
    private suspend fun presentPairing(
        bracket: Tournament<CompareViewModel.TournamentEntry>,
        s1: Contender<CompareViewModel.TournamentEntry>,
        s2: Contender<CompareViewModel.TournamentEntry>,
        round: Int,
    ): Boolean {
        update {
            it.copy(
                busy = true,
                roundNumber = round,
                comparisonInRound = comparisonInRound,
                comparisonsInRound = comparisonInRound - 1 + bracket.pairingsRemainingInRound(),
                slot1Id = s1.id,
                slot2Id = s2.id,
                slot1Flagged = favorites.isFlagged(s1.payload.descriptor.modelId),
                slot2Flagged = favorites.isFlagged(s2.payload.descriptor.modelId),
                status = null,
            )
        }

        presentedEntries += s1.id
        presentedEntries += s2.id
        val aReady = ensureGenerated(s1.payload)
        val bReady = ensureGenerated(s2.payload)

        if (aReady && bReady) {
            onBothReady(s1.id, s2.id)
            return true
        }
        val failed = setOfNotNull(s1.id.takeUnless { aReady }, s2.id.takeUnless { bReady })
        bracket.disqualifyPairing(failed)
        update {
            it.copy(status = if (failed.size == 2) "Both voices were disqualified" else "The successful voice advanced")
        }
        return false
    }

    // Both slots are ready and awaiting the user's blind pick: mark both as presented, bank the time
    // the user is about to spend listening/deciding (issue #112), and push the look-ahead further.
    private fun onBothReady(
        id1: String,
        id2: String,
    ) {
        presentedEntries += id1
        presentedEntries += id2
        bankedSeconds += (entryAudioSeconds[id1] ?: 0.0) + (entryAudioSeconds[id2] ?: 0.0)
        update { it.copy(busy = false, status = null) }
        schedulePrefetch()
    }

    // Launch the background prefetch pump if it isn't already running (issue #112). Idempotent, so
    // any event that frees time (a pairing shown, a replay) can safely re-trigger it.
    private fun schedulePrefetch() {
        if (!currentState().running || prefetchJob?.isActive == true) return
        prefetchJob = runScope?.launch { runPrefetch() }
    }

    // Generate upcoming entries ahead of the pairing the user is judging, one at a time, until the
    // banked time no longer affords running further ahead ([prefetchAhead]) or every entry is done.
    // Shares [generationLock] with foreground generation, so at most one engine is ever loaded (spec
    // rule 6) even though this runs concurrently with playback of the current slot.
    private suspend fun runPrefetch() {
        while (currentState().running && !currentState().complete) {
            val nextId = prefetchOrder.firstOrNull { it !in entryAudio && it !in failedEntries } ?: return
            val remaining = prefetchOrder.count { it !in entryAudio && it !in failedEntries }
            val estimate = if (generationSecondsLog.isEmpty()) DEFAULT_GEN_ESTIMATE_SECONDS else generationSecondsLog.average()
            val ahead = entryAudio.keys.count { it !in presentedEntries }
            val floor = (MIN_PREFETCH_AHEAD - ahead).coerceAtLeast(0)
            val capacity = (MAX_PREFETCH_AHEAD - ahead).coerceAtLeast(0)
            if (prefetchAhead(bankedSeconds, List(remaining) { estimate }, floor, capacity) == 0) return
            val entry = currentState().roster.firstOrNull { it.id == nextId } ?: return
            val ok = ensureGenerated(entry)
            if (ok) bankedSeconds -= lastGenerationSeconds
        }
    }

    private suspend fun playSlot(
        slot: Int?,
        entryId: String,
        fromIndex: Int,
    ) {
        trace("cache hit tournament contender=$entryId")
        val id = UUID.randomUUID().toString()
        val runId = currentState().operationId
        update { it.copy(playbackId = id, playingSlot = null, playback = it.playback.cancelActive()) }
        val audio = entryAudio.getValue(entryId)
        val onPhase: (PlaybackPhase, Throwable?) -> Unit = { phase, failure ->
            failure?.let { errorLog.recordFailure("tournament", it, FailureContext.PLAYING, operationId = runId) }
            update {
                if (it.operationId != runId || it.playbackId != id) it
                else it.copy(
                    playingSlot = slot.takeIf { phase == PlaybackPhase.PLAYING },
                    auditionPaused = false,
                    playback = it.playback + (entryId to phase),
                )
            }
        }
        val rate = entrySampleRate.getValue(entryId)
        play(audio, rate, "tournament contender=$entryId", fromIndex, { index ->
            val state = currentState()
            if (state.operationId == runId && state.playbackId == id && index >= fromIndex) {
                updateAuditionPosition(entryId, index.coerceAtMost(audio.count.value))
            }
        }, onPhase)
        val state = currentState()
        if (state.playbackId == id && state.playback[entryId] == PlaybackPhase.COMPLETED) {
            updateAuditionPosition(entryId, audio.count.value)
        }
    }

    // Generate (once) + measure this entry's real-time factor, exactly the way RtfEstimator/
    // BenchmarkViewModel measure it elsewhere: wall-clock around a real synthesize() drain, over the
    // audio-seconds actually produced. Cached by entry id so an entry that wins several rounds is
    // synthesized once and its measured RTF never gets diluted/overwritten by a repeat run. A prior
    // failure is remembered too (see [failedEntries]) so a repeat meeting never retries/re-logs it.
    // Guarded by [generationLock] so the foreground pairing and the background prefetch pump never
    // load two engines at once (spec rule 6); the cache is re-checked under the lock in case the
    // other path produced this same entry while this call was waiting.
    private suspend fun ensureGenerated(entry: CompareViewModel.TournamentEntry): Boolean {
        val runId = currentState().operationId
        return generationLock.withLock {
            if (entryAudio.containsKey(entry.id)) {
                trace("cache hit tournament contender=${entry.id}")
                return@withLock true
            }
            if (entry.id in failedEntries) return@withLock false
            var audio: GeneratedAudio? = null
            var startNanos = System.nanoTime()
            var sawLoad = false
            val setPhase: (InferencePhase) -> Unit = { phase ->
                if (phase == InferencePhase.LOADING) sawLoad = true
                if (phase == InferencePhase.LOADING || (phase == InferencePhase.GENERATING && !sawLoad)) {
                    startNanos = System.nanoTime()
                }
                update {
                    if (it.operationId != runId) it else it.copy(generation = it.generation + (entry.id to phase))
                }
            }
            val result = runCatching {
                check(entry.descriptor.sampleRate > 0) { "Invalid output sample rate" }
                val rendered = createAudio()
                audio = rendered
                val speech = generate(entry.descriptor, entry.voiceId, runText) { phase ->
                    if (phase != InferencePhase.READY) setPhase(phase)
                }
                withContext(ioDispatcher) {
                    val maxChunkSamples = (entry.descriptor.sampleRate / CLIP_CHUNKS_PER_SECOND).coerceAtLeast(1)
                    speech.requireSpeechPcm().collect { pcm ->
                        if (pcm.size <= maxChunkSamples) rendered.append(pcm)
                        else for (start in pcm.indices step maxChunkSamples) {
                            rendered.append(pcm.copyOfRange(start, (start + maxChunkSamples).coerceAtMost(pcm.size)))
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                rendered.markComplete()
                rendered
            }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                audio?.close()
                if (failure !is CancellationException) setPhase(InferencePhase.FAILED)
                errorLog.persistFailure(
                    "tournament", failure, FailureContext.GENERATING, entry.label, runId, ioDispatcher,
                )
                currentCoroutineContext().ensureActive()
                failedEntries += entry.id
                lastGenerationSeconds = 0.0
                return@withLock false
            }
            val elapsedSeconds = (System.nanoTime() - startNanos) / NANOS_PER_SECOND
            val rendered = result.getOrThrow()
            val audioSeconds = rendered.sampleCountUpTo(rendered.count.value).toDouble() / entry.descriptor.sampleRate
            entryAudio[entry.id] = rendered
            entrySampleRate[entry.id] = entry.descriptor.sampleRate
            entryAudioSeconds[entry.id] = audioSeconds
            entryRtf[entry.id] = elapsedSeconds / audioSeconds
            update {
                it.copy(
                    clipDurations = it.clipDurations + (entry.id to audioSeconds),
                    clipChunks = it.clipChunks + (entry.id to rendered.count.value),
                )
            }
            setPhase(InferencePhase.READY)
            lastGenerationSeconds = elapsedSeconds
            generationSecondsLog += elapsedSeconds
            if (generationSecondsLog.size > GEN_LOG_WINDOW) generationSecondsLog.removeAt(0)
            true
        }
    }

    /** Flag/downvote (or un-flag) the model behind a blind slot mid-tournament (issue #113d). Keeps
     * the comparison blind: only the slot number is user-facing; the model id is resolved internally
     * from the [slot1]/[slot2] mapping and never shown until the results page reveals identities. */
    fun flagSlot(slot: Int) {
        val contender = (if (slot == 1) slot1 else slot2) ?: return
        val modelId = contender.payload.descriptor.modelId
        val nowFlagged = !favorites.isFlagged(modelId)
        if (nowFlagged) {
            favorites.flagModel(modelId, reason = contender.payload.label, atMs = clock())
            flaggedThisRun += modelId
        } else {
            favorites.unflagModel(modelId)
            flaggedThisRun -= modelId
        }
        update {
            it.copy(
                slot1Flagged = if (slot == 1) nowFlagged else it.slot1Flagged,
                slot2Flagged = if (slot == 2) nowFlagged else it.slot2Flagged,
            )
        }
    }

    /** Toggle a revealed model as a favorite from the results page (issue #113c), mirroring the new
     * state back so the star re-renders. Backed by the shared [FavoritesStore]. */
    fun toggleFavoriteResultModel(modelId: String) {
        favorites.toggleFavoriteModel(modelId)
        update { it.copy(favoriteModelIds = favorites.favoriteModels().toSet()) }
    }

    /** Delete a flagged model after the tournament (issue #113d), through the SAME delete path the
     * Manage screen uses (injected [deleteModel]). Un-flags it and drops it from the review list. */
    fun deleteFlaggedModel(modelId: String) {
        runScope?.launch {
            if (!deleteModel(modelId)) return@launch
            favorites.unflagModel(modelId)
            flaggedThisRun -= modelId
            update { it.copy(flaggedReview = it.flaggedReview.filterNot { row -> row.modelId == modelId }) }
        }
    }

    // Reveal identities: the bracket's ranking() (place + judged win count, :core, unit-tested) is
    // mapped straight onto each entry's REVEALED label and its measured RTF from ensureGenerated, and
    // the models flagged during this run are surfaced (with labels) for delete/export (issue #113d).
    private fun finish(bracket: Tournament<CompareViewModel.TournamentEntry>) {
        prefetchJob?.cancel()
        val rows =
            bracket.ranking().map { ranked ->
                CompareViewModel.RevealedRankRow(
                    place = ranked.place,
                    label = ranked.contender.payload.label,
                    winsRecorded = ranked.winsRecorded,
                    realTimeFactor = entryRtf.getValue(ranked.contender.id),
                    entryId = ranked.contender.id,
                    modelId = ranked.contender.payload.descriptor.modelId,
                    voiceId = ranked.contender.payload.voiceId,
                )
            }
        val status = when (rows.size) {
            0 -> "No voices generated valid audio. No champion."
            1 -> "Only successful contender"
            else -> null
        }
        update {
            it.copy(
                running = false,
                busy = false,
                complete = true,
                slot1Id = null,
                slot2Id = null,
                playingSlot = null,
                disqualified = bracket.disqualified().map { entry -> entry.payload.label },
                revealedRanking = rows,
                favoriteModelIds = favorites.favoriteModels().toSet(),
                flaggedReview = flaggedThisRun.map { id -> CompareViewModel.FlaggedReviewRow(id, modelLabel(id)) },
                status = status,
            )
        }
    }
}


/** Single-elimination rounds with automatic byes. */
internal fun tournamentRoundCount(entries: Int): Int =
    if (entries < 2) 0 else Int.SIZE_BITS - (entries - 1).countLeadingZeroBits()
