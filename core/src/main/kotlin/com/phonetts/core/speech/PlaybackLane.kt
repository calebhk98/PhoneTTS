package com.phonetts.core.speech

import com.phonetts.core.audio.AudioSink
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

enum class PlaybackPhase { QUEUED, PLAYING, COMPLETED, CANCELLED, FAILED }

/** Keeps the output leased until the consumer and its hardware teardown have both returned. */
class PlaybackLane {
    private val lock = Mutex()

    class Run internal constructor(
        private val hardwareStop: () -> Unit,
        private val onPhase: (PlaybackPhase, Throwable?) -> Unit,
    ) {
        private var started = false
        private var stopped = false

        /** Serialize start and stop. A stopped run can never open a track after a seek or barge-in. */
        @Synchronized
        internal fun start(open: () -> Unit) {
            if (stopped) throw CancellationException()
            started = true
            open()
            report(PlaybackPhase.PLAYING)
        }

        @Synchronized
        internal fun control(action: () -> Unit) {
            if (started && !stopped) action()
        }

        @Synchronized
        fun stop() {
            if (stopped) return
            stopped = true
            if (started) hardwareStop()
        }

        internal fun report(
            phase: PlaybackPhase,
            failure: Throwable? = null,
        ) = onPhase(phase, failure)
    }

    fun newRun(
        hardwareStop: () -> Unit,
        onPhase: (PlaybackPhase, Throwable?) -> Unit,
    ): Run = Run(hardwareStop, onPhase)

    suspend fun play(
        run: Run,
        sink: AudioSink,
        block: suspend (AudioSink) -> Unit,
    ) {
        run.report(PlaybackPhase.QUEUED)
        runCatching {
            lock.withLock {
                val guarded =
                    object : AudioSink by sink {
                        override fun onFormat(sampleRate: Int) = run.start { sink.onFormat(sampleRate) }

                        override fun pause() = run.control(sink::pause)

                        override fun resume() = run.control(sink::resume)
                    }
                try {
                    block(guarded)
                    currentCoroutineContext().ensureActive()
                    run.report(PlaybackPhase.COMPLETED)
                } finally {
                    run.stop()
                }
            }
        }.onFailure { failure ->
            if (failure is CancellationException) {
                run.report(PlaybackPhase.CANCELLED)
            } else {
                run.report(PlaybackPhase.FAILED, failure)
            }
        }.getOrThrow()
    }
}
