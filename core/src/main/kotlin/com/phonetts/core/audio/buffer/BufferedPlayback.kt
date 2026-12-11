package com.phonetts.core.audio.buffer

import com.phonetts.core.audio.AudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

// Drives an [AudioSink] from a [GeneratedAudio] buffer, one chunk at a time, and can pause/resume
// WITHOUT stopping generation (the producer keeps appending to the same buffer while paused). It
// reads by index from the retained buffer, so pausing simply stops advancing the index and
// resuming continues from exactly where it left off - no audio is dropped and nothing is
// re-synthesized. Play the same buffer again from the start to replay already-generated audio.
//
// Reading strictly one chunk at a time by index is also what keeps GeneratedAudio's long-document
// spill mode (issue #34) bounded: [GeneratedAudio.chunkAt] may serve a below-live-window index from
// the scratch file, and because playback never snapshots the whole buffer, only the current chunk
// is ever resident - a spilled chunk is read from disk, handed to the sink, and released.
class BufferedPlayback {
    private val paused = MutableStateFlow(false)
    private val stopped = MutableStateFlow(false)

    // The sink of the in-flight [play] run, so [pause]/[resume] can halt/re-arm the hardware
    // IMMEDIATELY (mid-chunk) instead of only stopping the read-index advance between chunks - a
    // chunk is a whole sentence, so index-only pausing meant Pause didn't take effect until the
    // current sentence finished. Null outside a run.
    @Volatile
    private var activeSink: AudioSink? = null

    // Playback position, exposed so a caller can drive a progress indicator (issue #26). Both advance
    // as chunks are actually delivered to the sink (not as they are generated), so they reflect what
    // has been heard. A BufferedPlayback is single-use, so these start at 0 for each play session.
    private val playedSamplesState = MutableStateFlow(0L)
    private val playedChunksState = MutableStateFlow(0)

    /** Total samples delivered to the sink so far this run (elapsed position, in samples). */
    val playedSamples: StateFlow<Long> = playedSamplesState.asStateFlow()

    /** Chunks (== sentences) delivered to the sink so far this run. */
    val playedChunks: StateFlow<Int> = playedChunksState.asStateFlow()

    /**
     * True while this run is paused (see [pause]/[resume]). Public so a caller composing a single
     * derived state out of several [BufferedPlayback] runs (see `com.phonetts.core.speech.SpeechSession`)
     * can read it reactively instead of mirroring it into a second flag of its own.
     */
    val isPaused: StateFlow<Boolean> = paused.asStateFlow()

    fun pause() {
        paused.value = true
        // Halt the hardware now so playback stops mid-sentence, not at the next chunk boundary.
        activeSink?.pause()
    }

    fun resume() {
        // Re-arm the hardware first so a write parked inside the current chunk unblocks, then let the
        // read loop advance again.
        activeSink?.resume()
        paused.value = false
    }

    /** Stop this playback run for good. [play] returns after the current chunk. */
    fun stop() {
        stopped.value = true
    }

    /**
     * Feed [audio] to [sink] starting at [fromIndex]. Suspends at the live edge until more audio
     * is generated (or generation completes), and suspends while paused. Returns when the buffer
     * is fully drained and generation is complete, or [stop] is called.
     */
    suspend fun play(
        audio: GeneratedAudio,
        sampleRate: Int,
        sink: AudioSink,
        fromIndex: Int = 0,
    ) {
        awaitMore(audio, fromIndex)
        if (stopped.value || fullyDrained(audio, fromIndex)) {
            sink.onEnd()
            return
        }
        activeSink = sink
        try {
            sink.onFormat(sampleRate)
            if (paused.value) sink.pause()
            var index = fromIndex
            while (!stopped.value && !fullyDrained(audio, index)) {
                index = advanceOnce(audio, sink, index)
            }
            sink.onEnd()
        } finally {
            activeSink = null
        }
    }

    // True once every generated chunk has been delivered AND generation has finished.
    private fun fullyDrained(
        audio: GeneratedAudio,
        index: Int,
    ): Boolean = index >= audio.count.value && audio.complete.value

    // One step of the loop: wait out a pause, deliver the next ready chunk, or park at the live
    // edge until more is generated. Returns the (possibly advanced) playback index.
    private suspend fun advanceOnce(
        audio: GeneratedAudio,
        sink: AudioSink,
        index: Int,
    ): Int =
        when {
            paused.value -> {
                combine(paused, stopped) { isPaused, isStopped -> !isPaused || isStopped }.first { it }
                index
            }
            index < audio.count.value -> {
                val chunk = audio.chunkAt(index)
                sink.onChunk(chunk)
                playedSamplesState.value += chunk.size
                playedChunksState.value += 1
                index + 1
            }
            else -> {
                awaitMore(audio, index)
                index
            }
        }

    // Suspend until the buffer grows past [index], generation completes, or playback is stopped.
    private suspend fun awaitMore(
        audio: GeneratedAudio,
        index: Int,
    ) {
        combine(audio.count, audio.complete, stopped) { count, complete, isStopped ->
            count > index || complete || isStopped
        }.first { it }
    }
}
