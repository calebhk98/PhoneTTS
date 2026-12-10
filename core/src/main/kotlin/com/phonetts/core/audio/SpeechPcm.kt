package com.phonetts.core.audio

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Reject invalid PCM and require at least one sample before accepting a completed utterance. */
fun Flow<FloatArray>.requireSpeechPcm(): Flow<FloatArray> =
    flow {
        var hasSamples = false
        collect { chunk ->
            chunk.requireFinitePcm()
            hasSamples = hasSamples || chunk.isNotEmpty()
            emit(chunk)
        }
        check(hasSamples) { "The voice generated no audio" }
    }

fun FloatArray.requireFinitePcm() {
    check(all { it.isFinite() }) { "The voice generated invalid PCM samples" }
}
