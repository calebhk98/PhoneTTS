package com.phonetts.core.engine

/** PCM belonging to a zero-based input sentence. Several consecutive chunks can share a sentence. */
data class SynthesisChunk(val samples: FloatArray, val sentenceIndex: Int)
