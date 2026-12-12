package com.phonetts.app.speech

import com.phonetts.app.audio.AudioTrackSink
import com.phonetts.core.audio.AudioSink
import com.phonetts.app.diagnostics.traceSpeech
import com.phonetts.core.speech.PlaybackLane
import com.phonetts.core.speech.PlaybackPhase
import java.util.concurrent.atomic.AtomicLong
import com.phonetts.core.speech.SpeechSession

/**
 * The ONE physical audio output every screen that can play generated speech shares - the fix for
 * "start reading on Home, background it, open Compare and hit preview, and you get two audio
 * streams" (this session's mission). Before this, [com.phonetts.app.ui.TtsViewModel],
 * `CompareViewModel` and `MixVoicesViewModel` each built their OWN `AudioTrackSink`, so nothing
 * stopped two of them writing to two independent `AudioTrack`s at once - each screen's own
 * transport only ever barged in on ITSELF.
 *
 * [SpeechPlayer] is a thin barge-in gate in front of the shared [AudioTrackSink]: [play] remembers
 * which [SpeechSession] is currently attached and, whenever a DIFFERENT session asks to play,
 * stops the previous one first - so starting playback anywhere always wins over whatever was
 * audible before, exactly like a single-track media player, regardless of which screen it came
 * from. [SpeechSession] itself only ever reasons about its own consumer run (see its class doc);
 * this class is what makes "one at a time" true ACROSS sessions/screens, not just within one.
 *
 * A process-wide [shared] instance is the default every ViewModel constructor below falls back
 * to, so the fix applies with no `AppGraph`/`MainActivity` wiring required. For real dependency
 * injection (a fake in a test, or a future non-singleton lifecycle), pass an instance in instead -
 * see this class's own kdoc note in the mission report for the one-line `AppGraph` addition that
 * would replace the singleton default with a graph-provided instance.
 */
class SpeechPlayer(
    private val hardwareSink: AudioTrackSink = AudioTrackSink(),
) {
    // Whichever SpeechSession is currently attached to [hardwareSink] - the ONE thing that may be
    // audible right now. Null before anything has ever played, or once [stop] tears it down.
    @Volatile private var current: SpeechSession? = null
    @Volatile private var formattedOperation = 0L
    private val lane = PlaybackLane()
    private val sequence = AtomicLong()

    /** The shared raw output. Wrap it (e.g. a playback-only `TransformingSink`, issue #43) per call
     * for a transform that should apply to just one screen's playback - the wrapper still ends up
     * writing to this same physical track, so the barge-in guarantee still holds. */
    val sink: AudioSink get() = hardwareSink

    /**
     * Start (or seek) [session] playing through [outputSink] (defaults to the shared raw [sink]).
     * If a DIFFERENT session was the current owner, it is stopped first - this is the barge-in:
     * whichever screen calls [play] most recently wins the shared output. A repeat call with the
     * SAME [session] (a seek/skip on the screen that already owns playback) never stops itself.
     */
    fun play(
        session: SpeechSession,
        outputSink: AudioSink = sink,
        fromIndex: Int? = null,
        subject: String = "speech",
        onPlayback: (PlaybackPhase, Throwable?) -> Unit = { _, _ -> },
    ) {
        val previous = current
        if (previous != null && previous !== session) previous.stop()
        current = session
        val id = sequence.incrementAndGet()
        val trackedSink = object : AudioSink by outputSink {
            override fun onFormat(sampleRate: Int) {
                outputSink.onFormat(sampleRate)
                formattedOperation = id
            }
        }
        session.play(trackedSink, fromIndex, lane, hardwareSink::stop) { phase, error ->
            traceSpeech("playback ${phase.name} operation=$id subject=$subject")
            onPlayback(phase, error)
        }
    }

    fun playbackHead(session: SpeechSession): AudioTrackSink.PlaybackHead? =
        hardwareSink.playbackHead().takeIf { current === session && formattedOperation == sequence.get() }

    /** Pause whichever session currently owns playback. A no-op if nothing is attached. */
    fun pause(session: SpeechSession? = null) {
        if (session == null || current === session) current?.pause()
    }

    /** Resume whichever session currently owns playback. A no-op if nothing is attached. */
    fun resume(session: SpeechSession? = null) {
        if (session == null || current === session) current?.resume()
    }

    /**
     * Immediate hardware stop (issue #45: a barge-in must take effect at once, not at the next
     * chunk boundary) plus consumer teardown. If [session] is given and it is NOT the current
     * owner (this screen was already barged out by another one), this is a safe no-op - the
     * hardware belongs to whoever barged in, and this screen has nothing left to stop.
     */
    fun stop(session: SpeechSession? = null) {
        if (session != null && current !== session) return
        current?.stop()
        current = null
    }

    /** Forget [session] as the current owner without touching the hardware - for teardown
     * (`onCleared`) after the session itself has already been closed/stopped. */
    fun release(session: SpeechSession) {
        if (current === session) current = null
    }

    /** Start playback and wait for the sink to finish draining, or for playback to be stopped. */
    suspend fun playToCompletion(
        session: SpeechSession,
        outputSink: AudioSink = sink,
        subject: String = "speech",
        onPlayback: (PlaybackPhase, Throwable?) -> Unit = { _, _ -> },
    ) {
        play(session, outputSink, subject = subject, onPlayback = onPlayback)
        session.awaitPlaybackCompletion()
    }

    companion object {
        /** The process-wide default every ViewModel falls back to - see this class's kdoc. */
        val shared: SpeechPlayer by lazy { SpeechPlayer() }
    }
}
