package com.phonetts.engines.voxtream3

import com.phonetts.engines.voxtream3.VoXtreamModel.Companion.MIMI
import com.phonetts.engines.voxtream3.VoXtreamModel.Companion.MIMI_ROWS

/** Reuses GGUF decoder attention and carries the ONNX convolution overlap across frames. */
internal class MimiDecoder(private val model: VoXtreamModel) {
    private val stack = model.stacks.getValue(MIMI)
    private val spec = model.spec(MIMI)
    private var position = 0
    private var stemState = FloatArray(model.layout.codec.stem).tensor()
    private var pcmState = FloatArray(model.layout.codec.pcm).tensor()

    init {
        stack.reset()
    }

    fun decode(
        semantic: Int,
        acoustic: FloatArray,
    ): FloatArray {
        val code = semantic.coerceIn(0, model.config.codecVocab - 1)
        val stem =
            model.graph(
                "mimi_stem",
                "semantic" to longArrayOf(code.toLong()).tensor(1, 1, 1),
                "acoustic" to acoustic.tensor(1, model.dims.latentDim, 1),
                "state" to stemState,
            )
        stemState = stem.getValue("next_state")
        val transformer = transform(stem.floats("frame"))
        val pcm = model.graph("mimi_pcm", "frame" to transformer.tensor(1, spec.width, MIMI_ROWS), "state" to pcmState)
        pcmState = pcm.getValue("next_state")
        return pcm.floats("pcm").also { frame ->
            check(frame.size == model.config.pcmSamples && frame.all(Float::isFinite)) { "Mimi returned invalid PCM" }
        }
    }

    private fun transform(frames: FloatArray): FloatArray {
        val pad = spec.width + spec.headWidth
        require(frames.size == spec.width * MIMI_ROWS)
        val input = FloatArray(pad * MIMI_ROWS)
        for (row in 0 until MIMI_ROWS) {
            val mean = (0 until spec.width).sumOf { frames[it * MIMI_ROWS + row].toDouble() }.toFloat() / spec.width
            for (channel in 0 until spec.width) input[pad * row + channel] = frames[channel * MIMI_ROWS + row] - mean
            input[pad * row + spec.width] = spec.meanScale * mean
        }
        val oldest = position + MIMI_ROWS - spec.context
        if (oldest > 0) stack.dropBefore(oldest)
        val encoded = stack.decode(input, position, 1, MIMI_ROWS)
        position += MIMI_ROWS
        return FloatArray(frames.size).also { pcm ->
            for (row in 0 until MIMI_ROWS) restoreRow(pcm, encoded, row, pad)
        }
    }

    private fun restoreRow(
        output: FloatArray,
        encoded: FloatArray,
        row: Int,
        pad: Int,
    ) {
        val base = row * pad
        val meanIndex = base + spec.width
        val scale = 2 * spec.shift / (encoded[meanIndex + 1] - encoded[meanIndex + 2])
        val mean = encoded[meanIndex] * scale / (spec.meanScale * (1f - 1f / pad))
        val offset = spec.meanScale * mean / pad + mean
        for (channel in 0 until spec.width) output[channel * MIMI_ROWS + row] = encoded[base + channel] * scale + offset
    }
}
