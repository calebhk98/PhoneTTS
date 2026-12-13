package com.phonetts.core.audio

import com.phonetts.core.engine.SynthesisChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Reject invalid PCM and require at least one sample before accepting a completed utterance. */
fun Flow<FloatArray>.requireSpeechPcm(): Flow<FloatArray> = requireSpeechSamples { it }

fun Flow<SynthesisChunk>.requirePositionedSpeechPcm(): Flow<SynthesisChunk> =
    requireSpeechSamples(SynthesisChunk::samples)

private fun <T> Flow<T>.requireSpeechSamples(samples: (T) -> FloatArray): Flow<T> =
    flow {
        var hasSamples = false
        collect { chunk ->
            val pcm = samples(chunk)
            pcm.requireFinitePcm()
            hasSamples = hasSamples || pcm.isNotEmpty()
            emit(chunk)
        }
        if (!hasSamples) throw InvalidSpeechException("The voice generated no audio")
    }

fun FloatArray.requireFinitePcm() {
    if (any { !it.isFinite() }) throw InvalidSpeechException("The voice generated invalid PCM samples")
}
