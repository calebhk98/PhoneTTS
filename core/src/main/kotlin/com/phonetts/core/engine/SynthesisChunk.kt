package com.phonetts.core.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** PCM belonging to a zero-based input sentence. Several consecutive chunks can share a sentence. */
data class SynthesisChunk(val samples: FloatArray, val sentenceIndex: Int)

/** An engine that annotates its PCM stream with input sentence positions. */
interface PositionedVoiceEngine : VoiceEngine {
    fun synthesizeWithPositions(
        text: String,
        voiceId: String,
        params: SynthesisParams,
    ): Flow<SynthesisChunk>

    override fun synthesize(
        text: String,
        voiceId: String,
        params: SynthesisParams,
    ): Flow<FloatArray> = synthesizeWithPositions(text, voiceId, params).map { it.samples }
}

/** Adapt sentence-at-a-time engines through their existing synthesis entry point. */
fun VoiceEngine.synthesizeWithPositions(
    text: String,
    voiceId: String,
    params: SynthesisParams,
): Flow<SynthesisChunk> {
    if (this is PositionedVoiceEngine) return synthesizeWithPositions(text, voiceId, params)
    return flow {
        var sentenceIndex = 0
        synthesize(text, voiceId, params).collect { emit(SynthesisChunk(it, sentenceIndex++)) }
    }
}
