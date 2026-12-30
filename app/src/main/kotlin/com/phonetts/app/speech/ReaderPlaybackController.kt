package com.phonetts.app.speech

import com.phonetts.core.audio.transform.TempoStretch
import com.phonetts.core.speech.PlaybackPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import com.phonetts.core.metrics.SynthesisOperation
import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.diagnostics.recordFailure
import com.phonetts.app.diagnostics.traceSpeech
import com.phonetts.app.AppGraph
import com.phonetts.app.playback.GenerationNotifier
import com.phonetts.core.audio.AudioSink
import com.phonetts.core.audio.buffer.ChunkSpill
import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.audio.requirePositionedSpeechPcm
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.engine.PositionedVoiceEngine
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.metrics.GenerationStats
import com.phonetts.core.metrics.ListeningTimeEstimator
import com.phonetts.core.metrics.WordCounter
import com.phonetts.core.metrics.trackGeneration
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.prefs.DocumentPosition
import com.phonetts.core.registry.InferencePhase
import com.phonetts.core.speech.SentenceChunkIndex
import com.phonetts.core.speech.SpeechSession
import com.phonetts.core.text.TextChunker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The main reader's transport + generation, rebuilt on [SpeechSession] (mission: adopt core/speech,
 * and in doing so stop `TtsViewModel` being the one file every playback-shaped change has to touch).
 *
 * Replaces `TtsViewModel`'s old `GenSession`/`playback`/`genJob`/`playJob`/`playbackRunToken` quartet.
 * [State.playing]/[State.paused]/[State.currentSentenceIndex] are DERIVED from one [SpeechSession]'s
 * `state` (never hand-written - see [trackProgress]), which is what let the token guard against a
 * superseded run clobbering shared flags be deleted rather than ported: a stale run's flows simply
 * are not observed anymore once a new [Attempt] replaces it (see [SpeechSession]'s own class doc).
 *
 * One [Attempt] (a [SpeechSession] plus the document sentence its buffer starts at) is retained at a
 * time, keyed by model+voice+text+params ([GenKey]) exactly like the old `GenSession`/`GenKey` pair -
 * so skipping/seeking within one document reuses the same generation instead of restarting it, and a
 * document/voice/param change abandons the old one via a missing buffered sentence.
 *
 * Playback goes through the shared [player] ([SpeechPlayer]) so this screen barges in on (and is
 * barged in on by) Compare/Mix Voices sharing the same physical output.
 *
 * Deliberate, disclosed behavior change from adopting [SpeechSession] (see the mission report): the
 * transport [stop] no longer cancels in-flight generation - it only halts audible playback. The
 * producer keeps filling the buffer in the background exactly as [SpeechSession]'s own class doc
 * describes, so a subsequent [playFrom] resumes instantly with MORE audio already generated than
 * before, rather than starting over. Switching model/voice/params (which unloads the engine) still
 * needs the stronger [abandon], which fully cancels generation.
 */
class ReaderPlaybackController(
    private val graph: AppGraph,
    private val player: SpeechPlayer,
    private val scope: CoroutineScope,
    private val notifier: GenerationNotifier,
    private val statsRecorder: PlaybackStatsRecorder = PlaybackStatsRecorder(graph),
) {
    /** One document/voice/parameter selection a caller wants to play or generate. */
    data class Selection(
        val descriptor: ModelDescriptor,
        val voiceId: String,
        val text: String,
        val paramValues: Map<String, Float>,
        val longDocumentMode: Boolean,
        val libraryDocumentId: String? = null,
    ) {
        val speed: Float get() = SynthesisParams(paramValues).speed
    }

    /** The transport's one SSOT snapshot - see this class's kdoc for why every field here is
     * derived from [SpeechSession.state], never written by hand from an action function. */
    data class State(
        val playing: Boolean = false,
        val paused: Boolean = false,
        /**
         * Generation is still filling the buffer. Deliberately independent of [playing]: stopping
         * audio does NOT stop generation, so a user can listen, stop, come back later and find the
         * document already synthesized ahead. Derived from the session, never written by hand.
         */
        val generating: Boolean = false,
        /** Sentences generated so far, for the "still generating" readout. */
        val sentencesReady: Int = 0,
        val currentSentenceIndex: Int? = null,
        val audiblePosition: SentencePosition? = null,
        val playbackElapsedMillis: Long = 0,
        val playbackTotalMillis: Long = 0,
        val playbackTotalExact: Boolean = false,
        val playbackPositionKnown: Boolean = false,
        val buffering: Boolean = false,
        val bufferedMillis: Long = 0,
        val playbackCompleted: Boolean = false,
        val stats: GenerationStats? = null,
        val status: String? = null,
        val playbackFailure: String? = null,
        val resumeSentenceIndex: Int? = null,
        val resumeDocumentId: String? = null,
    )

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    private data class GenKey(
        val modelId: String,
        val voiceId: String,
        val text: String,
        val paramValues: Map<String, Float>,
    )

    // One retained generation attempt, with its document-relative start sentence.
    private class Attempt(
        val key: GenKey,
        val fromSentence: Int,
        val session: SpeechSession,
        val sampleRate: Int,
        val engineId: String,
        val documentId: String,
        val libraryDocumentId: String?,
    ) {
        @Volatile var streamsSentences = false
        var lastRecordedSamples = 0L
        var timeline: ListeningTimeline? = null
        var readRecorded = false
        var completionRecorded = false

        val chunkIndex = SentenceChunkIndex()

        fun bufferIndexFor(sentence: Int): Int? {
            val snapshot = session.state.value
            val index = chunkIndex.firstChunkOf(sentence - fromSentence, snapshot.sentencesReady)
            return index ?: 0.takeIf { sentence == fromSentence && snapshot.generationError == null }
        }

        fun documentSentence(
            chunk: Int,
            available: Int,
        ): Int = fromSentence + chunkIndex.sentenceAt(chunk, available)

        fun readySentenceCount(available: Int): Int =
            if (available == 0) 0 else chunkIndex.sentenceAt(available - 1, available) + 1

        fun sampleCountUpTo(localIndex: Int): Long = session.producer.audio.sampleCountUpTo(localIndex)
    }

    private class ListeningTimeline(
        firstChunk: Int,
        val tempo: TempoStretch?,
        val originalEstimateMillis: Long,
        val fromSegment: Int,
        val remainingSegments: Int,
    ) {
        var countedChunks = firstChunk
        val frameIndex = SentenceFrameIndex()
        var playedFrames: Long? = null
        @Volatile var finished = false
    }

    @Volatile
    private var attempt: Attempt? = null
    private var generationJob: Job? = null
    private var progressJob: Job? = null

    /** The saved resume point for [documentId], but only if it still describes what would be
     * generated now (same engine/voice/speed) - see `TtsViewModel.play`'s original kdoc for why. */
    fun validatedResumeIndex(
        descriptor: ModelDescriptor,
        voiceId: String,
        speed: Float,
        documentId: String,
    ): Int? {
        val saved = graph.documentMemory.resume(documentId) ?: return null
        if (saved.sentenceIndex <= 0) return null
        if (saved.engineId != descriptor.engineId) return null
        if (saved.voiceId != voiceId) return null
        if (saved.speed != speed) return null
        return saved.sentenceIndex
    }

    /**
     * Play (generate-and-stream, or seek within what is already generated) [selection] from
     * document sentence [startSentenceIndex]. Reuses the retained [Attempt] when its key matches
     * and it already covers [startSentenceIndex] (pure seek, no re-synthesis); otherwise abandons
     * whatever was retained and starts a fresh one.
     */
    fun playFrom(
        selection: Selection,
        startSentenceIndex: Int,
        documentId: String,
        outputSink: AudioSink,
        onEngineLoaded: (ModelDescriptor) -> Unit,
        onModelLoaded: (String?) -> Unit,
        tempoFactor: Float? = null,
    ) {
        val key = keyFor(selection)
        val estimate = listeningEstimate(selection, startSentenceIndex, tempoFactor)
        val reusable = attempt?.takeIf { it.key == key && it.documentId == documentId }
        val offset = reusable?.bufferIndexFor(startSentenceIndex)
        if (reusable != null && offset != null) {
            if (offset < reusable.session.producer.ready.value) {
                traceSpeech("cache hit reader model=${selection.descriptor.modelId} sentence=$startSentenceIndex")
            }
            playAttempt(reusable, outputSink, offset, estimate)
            return
        }
        val fresh = createAttempt(selection, startSentenceIndex, documentId)
        mutableState.update { it.copy(status = null, stats = null) }
        playAttempt(fresh, outputSink, index = 0, estimate)
        launchGeneration(fresh, selection, startSentenceIndex, documentId, onEngineLoaded, onModelLoaded)
    }

    private fun playAttempt(target: Attempt, sink: AudioSink, index: Int, estimate: ListeningEstimate) {
        val timeline = estimate.timeline(index, target.fromSentence)
        resetListeningClock(estimate.millis)
        target.timeline = timeline
        target.readRecorded = false
        target.completionRecorded = false
        mutableState.update { it.copy(playbackFailure = null) }
        player.play(target.session, sink, index, subject = "reader ${target.key.modelId}") { phase, error ->
            if (phase == PlaybackPhase.COMPLETED) timeline.finished = true
            if (error == null) return@play
            val message = graph.durableErrorLog.recordFailure("reader", error, FailureContext.PLAYING, target.key.modelId)
            if (attempt === target) mutableState.update { it.copy(playbackFailure = message) }
        }
    }

    /** Generate [selection] WITHOUT playing it (the "Generate" action) - the same one generation
     * path, just never attached to the shared player. */
    fun generateOnly(
        selection: Selection,
        documentId: String,
        onEngineLoaded: (ModelDescriptor) -> Unit,
        onModelLoaded: (String?) -> Unit,
    ) {
        val fresh = createAttempt(selection, startSentenceIndex = 0, documentId)
        val estimate = listeningEstimate(selection, startSegment = 0, tempoFactor = null)
        fresh.timeline = estimate.timeline(index = 0, generationStart = 0)
        resetListeningClock(estimate.millis)
        mutableState.update { it.copy(status = null, playbackFailure = null, stats = null) }
        launchGeneration(fresh, selection, startSentenceIndex = 0, documentId, onEngineLoaded, onModelLoaded)
    }

    /** Pause whichever run is currently attached to the shared player. */
    fun pause() { attempt?.session?.let(player::pause) }

    /** Resume whichever run is currently attached to the shared player - no re-synthesis. */
    fun resume() { attempt?.session?.let(player::resume) }

    /**
     * Stop audible playback NOW (hardware halt + consumer teardown) and remember where it got to.
     * Generation, if still running, is deliberately left alone - see this class's kdoc.
     */
    fun stop(
        descriptor: ModelDescriptor?,
        voiceId: String?,
        speed: Float,
        documentId: String?,
    ) {
        rememberPosition(descriptor, voiceId, speed, documentId)
        player.stop(attempt?.session)
        notifier.clear()
        attempt?.timeline = null
        mutableState.update {
            it.copy(playbackElapsedMillis = 0, playbackTotalMillis = 0, currentSentenceIndex = null,
                audiblePosition = null, playbackTotalExact = false, playbackPositionKnown = false, buffering = false, playbackCompleted = false,
                bufferedMillis = 0)
        }
    }

    /**
     * The stronger teardown for a document/voice/parameter change (or ViewModel destruction):
     * [stop] plus fully cancelling generation and releasing the retained buffer (its spill scratch
     * file, if any). Never call this for a pause/seek - it throws away ahead-generated audio.
     */
    fun abandon(
        descriptor: ModelDescriptor?,
        voiceId: String?,
        speed: Float,
        documentId: String?,
    ) {
        stop(descriptor, voiceId, speed, documentId)
        val current = attempt
        if (current != null) checkpointListening(current, current.session.state.value.currentSentence)
        generationJob?.cancel()
        generationJob = null
        progressJob?.cancel()
        progressJob = null
        if (current != null) {
            player.release(current.session)
            current.session.close()
        }
        attempt = null
        mutableState.update {
            it.copy(playing = false, paused = false, generating = false, sentencesReady = 0,
                playbackFailure = null, stats = null, status = null)
        }
    }

    private fun keyFor(selection: Selection) =
        GenKey(selection.descriptor.modelId, selection.voiceId, selection.text, selection.paramValues)

    private fun createAttempt(
        selection: Selection,
        startSentenceIndex: Int,
        documentId: String,
    ): Attempt {
        val descriptor = selection.descriptor
        val audio = newGeneratedAudio(descriptor, selection.longDocumentMode)
        val session = SpeechSession(scope, Dispatchers.IO, descriptor.sampleRate, audio)
        val fresh = Attempt(
            keyFor(selection), startSentenceIndex, session, descriptor.sampleRate, descriptor.engineId,
            documentId, selection.libraryDocumentId,
        )
        val previous = attempt
        if (previous != null && previous !== fresh) previous.session.close()
        attempt = fresh
        trackProgress(fresh)
        return fresh
    }

    private fun newGeneratedAudio(
        descriptor: ModelDescriptor,
        longDocumentMode: Boolean,
    ): GeneratedAudio {
        // Always bound retained audio. The preference selects a smaller window, never disables
        // the ceiling: paused/stopped playback may keep generating an entire book.
        val windowSeconds = if (longDocumentMode) SPILL_WINDOW_SECONDS else DEFAULT_WINDOW_SECONDS
        return GeneratedAudio(ChunkSpill(graph.newSpillFile(), descriptor.sampleRate * windowSeconds))
    }

    private fun launchGeneration(
        fresh: Attempt,
        selection: Selection,
        startSentenceIndex: Int,
        documentId: String,
        onEngineLoaded: (ModelDescriptor) -> Unit,
        onModelLoaded: (String?) -> Unit,
    ) {
        val effectiveText = sentencesFrom(selection.text, startSentenceIndex)
        generationJob?.cancel()
        generationJob =
            scope.launch {
                val ok =
                    runGeneration(
                        fresh,
                        selection.descriptor,
                        selection.voiceId,
                        selection.paramValues,
                        effectiveText,
                        documentId,
                        onEngineLoaded,
                    )
                if (attempt === fresh) onModelLoaded(if (ok) selection.descriptor.modelId else null)
            }
    }

    @Suppress("LongParameterList")
    private suspend fun runGeneration(
        attempt: Attempt,
        descriptor: ModelDescriptor,
        voiceId: String,
        paramValues: Map<String, Float>,
        effectiveText: String,
        documentId: String,
        onEngineLoaded: (ModelDescriptor) -> Unit,
    ): Boolean {
        val totalSentencesHint = TextChunker.intoSentences(effectiveText).size
        val params = SynthesisParams(paramValues)
        val totalWords = WordCounter.count(effectiveText)
        val synthesis = graph.engineManager.synthesizeWithPositions(
            descriptor, voiceId, effectiveText, params,
            operation = SynthesisOperation.READING,
            onPhase = { phase ->
                val label = when (phase) {
                    InferencePhase.QUEUED -> "Queued for generation…"
                    InferencePhase.LOADING -> "Loading voice…"
                    InferencePhase.GENERATING -> "Generating…"
                    else -> null
                }
                if (label != null && this.attempt === attempt) mutableState.update { it.copy(status = label) }
            },
            onLoaded = { engine ->
                attempt.streamsSentences = engine is PositionedVoiceEngine
                withContext(scope.coroutineContext.minusKey(Job)) {
                    if (this@ReaderPlaybackController.attempt === attempt) {
                        onEngineLoaded(descriptor)
                        notifier.start(totalSentencesHint)
                    }
                }
            },
        )
        var sentence = -1
        val flow = flow {
            val subject = "${descriptor.modelId}, voice=$voiceId"
            graph.operationJournal.begin(
                "reader generation", subject, "sentence=${attempt.fromSentence} remainingSentences=$totalSentencesHint",
            ).use { entry ->
                emitAll(synthesis.requirePositionedSpeechPcm().map { chunk ->
                    if (sentence != chunk.sentenceIndex && chunk.sentenceIndex % BREADCRUMB_SENTENCE_INTERVAL == 0) {
                        entry.checkpoint("sentence=${attempt.fromSentence + chunk.sentenceIndex} remainingSentences=$totalSentencesHint")
                    }
                    sentence = chunk.sentenceIndex
                    attempt.chunkIndex.append(sentence)
                    chunk.samples
                })
            }
        }
                .trackGeneration(descriptor.sampleRate, totalWords = totalWords, totalChunks = totalSentencesHint)
                .onEach { (_, measured) ->
                    if (this.attempt !== attempt) return@onEach
                    val stats = measured.copy(chunksDone = sentence + 1)
                    notifier.update(stats)
                    // "Loading voice…"/"Generating…" only cover the gap before audio exists; once
                    // the first chunk lands, the live stats readout takes over.
                    mutableState.update { it.copy(stats = stats, status = null) }
                }.map { it.first }
        attempt.session.start(flow, totalSentencesHint)
        attempt.session.awaitGenerationCompletion()
        if (this.attempt !== attempt) return false
        notifier.clear()
        val error = attempt.session.producer.failure.value
        if (error != null) {
            recordFailure(attempt, descriptor, voiceId, paramValues, documentId, error)
            return false
        }
        statsRecorder.recordGeneration(effectiveText)
        return true
    }

    // Map the consumer's played chunk position to the document sentence for error recovery.
    @Suppress("LongParameterList")
    private suspend fun recordFailure(
        attempt: Attempt,
        descriptor: ModelDescriptor,
        voiceId: String,
        paramValues: Map<String, Float>,
        documentId: String,
        error: Throwable,
    ) {
        if (this.attempt === attempt) notifier.clear()
        val status = graph.durableErrorLog.persistFailure(
            "reader", error, FailureContext.GENERATING, "${descriptor.displayName} (${descriptor.modelId}), voice=$voiceId",
        )
        if (this.attempt !== attempt) return
        val s = attempt.session.state.value
        val resumeIndex = attempt.documentSentence(s.currentSentence, s.sentencesReady)
        val speed = SynthesisParams(paramValues).speed
        graph.documentMemory.record(DocumentPosition(documentId, descriptor.engineId, voiceId, speed, resumeIndex, descriptor.modelId))
        mutableState.update {
            it.copy(
                status = status,
                resumeSentenceIndex = resumeIndex.takeIf { idx -> idx > 0 },
                resumeDocumentId = documentId,
            )
        }
    }

    private fun rememberPosition(
        descriptor: ModelDescriptor?,
        voiceId: String?,
        speed: Float,
        documentId: String?,
    ) {
        val a = attempt ?: return
        if (descriptor == null || voiceId == null || documentId == null || a.timeline?.finished == true) return
        val snapshot = a.session.state.value
        val heard = a.documentSentence(snapshot.currentSentence, snapshot.sentencesReady)
        if (heard <= 0) return
        graph.documentMemory.record(DocumentPosition(documentId, descriptor.engineId, voiceId, speed, heard, descriptor.modelId))
        mutableState.update { it.copy(resumeSentenceIndex = heard, resumeDocumentId = documentId) }
    }

    // One collector per Attempt, for its whole lifetime - reused across every seek within the same
    // session (state reactively follows whichever consumer run is current; see SpeechSession's own
    // class doc), so this never needs restarting on a seek the way the old per-call progressJob did.
    private fun trackProgress(attempt: Attempt) {
        progressJob?.cancel()
        progressJob =
            scope.launch {
                launch {
                    while (isActive) {
                        updateListeningTimeline(attempt)
                        delay(if (attempt.session.state.value.isPlaying) POSITION_POLL_MILLIS else IDLE_POLL_MILLIS)
                    }
                }
                var wasActive = false
                attempt.session.state.collect { s ->
                    val active = s.isPlaying || s.isPaused
                    // A run just ended (natural completion, a barge-in from another screen, or an
                    // explicit stop) - checkpoint listening time here so every ending is counted
                    // exactly once, not just an explicit Stop tap.
                    if (wasActive && !active) checkpointListening(attempt, s.currentSentence)
                    wasActive = active
                    mutableState.update {
                        it.copy(
                            audiblePosition = it.audiblePosition.takeIf { active },
                            playing = s.isPlaying,
                            paused = s.isPaused,
                            generating = s.isGenerating,
                            sentencesReady = attempt.readySentenceCount(s.sentencesReady),
                            currentSentenceIndex =
                                if (active) attempt.documentSentence(s.currentSentence, s.sentencesReady) else null,
                        )
                    }
                }
            }
    }

    private fun updateListeningTimeline(attempt: Attempt) {
        if (this.attempt !== attempt) return
        val session = attempt.session.state.value
        val timeline = attempt.timeline ?: return
        val head = player.playbackHead(attempt.session)
        val audio = attempt.session.producer.audio
        val count = audio.count.value
        while (timeline.countedChunks < count) {
            val index = timeline.countedChunks++
            val samples = (audio.sampleCountUpTo(index + 1) - audio.sampleCountUpTo(index)).toInt()
            val outputFrames = timeline.tempo?.outputSampleCount(samples, attempt.sampleRate) ?: samples
            timeline.frameIndex.append(attempt.documentSentence(index, count), outputFrames.toLong())
        }
        val bufferedMillis = timeline.frameIndex.frames * MILLIS_PER_SECOND / attempt.sampleRate
        val frames = if (timeline.finished) timeline.frameIndex.frames else head?.playedFrames ?: timeline.playedFrames
        timeline.playedFrames = frames
        val audible = if (frames != null && (session.isPlaying || session.isPaused)) {
            timeline.frameIndex.position(frames, session.isComplete || !attempt.streamsSentences)
        } else null
        val elapsed = frames?.let { it * MILLIS_PER_SECOND / attempt.sampleRate } ?: 0
        val waiting = session.isPlaying && !session.isComplete &&
            session.currentSentence >= session.sentencesReady && (head == null || head.playedFrames >= head.writtenFrames)
        val readySegments = (attempt.readySentenceCount(count) - timeline.fromSegment).coerceIn(0, timeline.remainingSegments)
        val remainingFraction = 1.0 - readySegments.toDouble() / timeline.remainingSegments
        val estimatedTotal = bufferedMillis + (timeline.originalEstimateMillis * remainingFraction).toLong()
        mutableState.update {
            it.copy(
                audiblePosition = audible,
                playbackElapsedMillis = elapsed,
                playbackPositionKnown = frames != null,
                playbackTotalMillis = if (session.isComplete) bufferedMillis else estimatedTotal,
                playbackTotalExact = session.isComplete,
                buffering = waiting,
                bufferedMillis = (bufferedMillis - elapsed).coerceAtLeast(0L),
                playbackCompleted = timeline.finished,
            )
        }
        if (timeline.finished && !attempt.completionRecorded) {
            attempt.completionRecorded = true
            val key = attempt.key
            graph.documentMemory.record(
                DocumentPosition(attempt.documentId, attempt.engineId, key.voiceId, SynthesisParams(key.paramValues).speed, 0, key.modelId),
            )
            mutableState.update { it.copy(resumeSentenceIndex = null, resumeDocumentId = attempt.documentId) }
        }
        if (frames != null && frames > 0 && !attempt.readRecorded) {
            attempt.readRecorded = true
            scope.launch(Dispatchers.IO) { graph.documentLibrary.markRead(attempt.libraryDocumentId ?: attempt.documentId, System.currentTimeMillis()) }
        }
    }

    private fun checkpointListening(
        attempt: Attempt,
        localIndex: Int,
    ) {
        val samples = attempt.sampleCountUpTo(localIndex)
        val delta = samples - attempt.lastRecordedSamples
        attempt.lastRecordedSamples = samples
        if (delta <= 0) return
        val millis = if (attempt.sampleRate > 0) delta * MILLIS_PER_SECOND / attempt.sampleRate else 0L
        statsRecorder.recordListening(attempt.key.modelId, millis)
    }

    private data class ListeningEstimate(val millis: Long, val start: Int, val segments: Int, val tempo: Float?) {
        fun timeline(index: Int, generationStart: Int) =
            ListeningTimeline(index, tempo?.let(::TempoStretch), millis, start - generationStart, segments)
    }

    private fun listeningEstimate(selection: Selection, startSegment: Int, tempoFactor: Float?): ListeningEstimate {
        val remaining = TextChunker.intoSentences(selection.text).drop(startSegment)
        val words = remaining.sumOf(WordCounter::count)
        val seconds = ListeningTimeEstimator.estimateSeconds(words, selection.speed)
        return ListeningEstimate(
            (seconds * MILLIS_PER_SECOND / (tempoFactor ?: 1f)).toLong(),
            startSegment, remaining.size.coerceAtLeast(1), tempoFactor,
        )
    }

    private fun resetListeningClock(estimatedMillis: Long) {
        mutableState.update {
            it.copy(
                playbackTotalMillis = estimatedMillis, playbackElapsedMillis = 0,
                audiblePosition = null, playbackTotalExact = false, playbackPositionKnown = false,
                buffering = false, playbackCompleted = false, bufferedMillis = 0,
            )
        }
    }

    // The text from sentence [startIndex] onward, re-joined for the one generation path - identical
    // to the old TtsViewModel.sentencesFrom, moved here since generation now lives here.
    private fun sentencesFrom(
        text: String,
        startIndex: Int,
    ): String {
        if (startIndex <= 0) return text
        val remaining = TextChunker.intoSentences(text).drop(startIndex)
        return remaining.joinToString(" ").ifBlank { text }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
        const val POSITION_POLL_MILLIS = 75L
        const val IDLE_POLL_MILLIS = 200L
        const val BREADCRUMB_SENTENCE_INTERVAL = 8

        // Seconds of audio kept resident in RAM before long-document mode spills older chunks to
        // disk (issue #34) - same policy constant the old TtsViewModel used.
        const val SPILL_WINDOW_SECONDS = 30
        const val DEFAULT_WINDOW_SECONDS = 120
    }
}
