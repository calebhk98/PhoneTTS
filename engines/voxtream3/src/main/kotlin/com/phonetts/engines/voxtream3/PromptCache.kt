package com.phonetts.engines.voxtream3

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Model-specific acoustic prompt, reusable across languages and synthesis requests. */
internal class PromptCache(val frames: Int, val codes: IntArray, val speaker: FloatArray) {
    fun delayed(config: GeneratorConfig): LongArray {
        val length = frames + 1
        val size = length * config.codebooks
        val output = LongArray(size * 2) { config.audioPad.toLong() }
        for (index in 0 until size) {
            val codebook = index / length
            // Semantic stream has only the start pad. Acoustic codebooks are one frame behind it.
            val frame = index % length - if (codebook == 0) 1 else 2
            if (frame < 0) continue
            output[index] = codes[codebook * frames + frame].toLong()
            output[index + size] = config.codecVocab.toLong()
        }
        return output
    }

    companion object {
        fun read(
            file: File,
            config: GeneratorConfig,
            speakerDim: Int,
        ): PromptCache {
            val maxAudioBytes = config.maxPromptFrames * config.codebooks * Short.SIZE_BYTES
            val bound = HEADER_BYTES + maxAudioBytes + speakerDim * Float.SIZE_BYTES
            require(file.length() in HEADER_BYTES.toLong()..bound.toLong()) { "Invalid VoXtream3 prompt cache length" }
            val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.int == MAGIC) { "Unknown VoXtream3 prompt cache format" }
            val frames = bytes.int
            require(frames in 1..config.maxPromptFrames)
            require(bytes.remaining() == frames * config.codebooks * Short.SIZE_BYTES + speakerDim * Float.SIZE_BYTES)
            val codes = IntArray(frames * config.codebooks) { bytes.short.toInt() }
            require(codes.all { it in 0 until config.codecVocab })
            val speaker = FloatArray(speakerDim) { bytes.float }
            require(speaker.all(Float::isFinite) && speaker.any { it != 0f })
            return PromptCache(frames, codes, speaker)
        }

        // Little-endian bytes VX3P, then uint32 frame count, codebook-major uint16 and float32 speaker values.
        private const val MAGIC = 0x50335856
        private const val HEADER_BYTES = 8
    }
}
