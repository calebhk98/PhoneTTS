package com.phonetts.engines.voxtream3

import com.phonetts.core.runtime.Tensor
import com.phonetts.engines.voxtream3.VoXtreamModel.Companion.DEPTH
import com.phonetts.engines.voxtream3.VoXtreamModel.Companion.MOG

/** Three greedy depth codebooks, then the mixture mode for all remaining codebooks. */
internal class AcousticFrame(private val model: VoXtreamModel) {
    private val width = model.dims.width
    private val depth = model.stacks.getValue(DEPTH)
    private val mog = model.stacks.getValue(MOG)
    private val depthGamma = Tensor.scalarFloat(model.config.depthGamma)
    private val mogGamma = Tensor.scalarFloat(model.config.mogGamma)

    fun generate(
        semantic: Int,
        hidden: FloatArray,
    ): Acoustic {
        depth.reset()
        val codes = LongArray(1 + model.dims.depthSteps)
        codes[0] = semantic.toLong()
        val semanticEmbedding = AudioEmbeddings(model, codes).rows.copyOf(width)
        var input = hidden + semanticEmbedding + semanticEmbedding
        var positions = 0
        var states = FloatArray(0)
        val prefix = FloatArray(model.dims.latentDim)
        for (level in 0 until model.dims.depthSteps) {
            states = depth.decode(input, positions, 2, 2)
            positions += input.size / (width * 2)
            val result =
                model.graph(
                    "depth",
                    "hidden" to states.tensor(2, width),
                    "level" to longArrayOf(level.toLong()).tensor(),
                    "gamma" to depthGamma,
                )
            codes[level + 1] = result.getValue("code").asLongs().single()
            val latent = result.floats("prefix")
            for (index in prefix.indices) prefix[index] += latent[index]
            val embedding = result.floats("embedding")
            input = embedding + embedding
        }
        val latent = mix(states, hidden, prefix)
        val next = latent.floats("next_latent")
        val embeddings = AudioEmbeddings(model, codes).sum(next)
        return Acoustic(embeddings, latent.floats("acoustic"))
    }

    private fun mix(
        states: FloatArray,
        hidden: FloatArray,
        prefix: FloatArray,
    ): Map<String, Tensor> {
        val input =
            model.graph(
                "mog_input",
                "depth" to states.tensor(2, width),
                "temporal" to hidden.tensor(2, width),
                "prefix" to prefix.tensor(1, prefix.size),
            ).floats("input")
        val scale = model.spec(MOG).inputScale
        for (index in input.indices) input[index] *= scale
        mog.reset()
        val features = mog.decode(input, 0, 1, 2)
        return model.graph(
            "mog_output",
            "features" to features.tensor(2, width),
            "prefix" to prefix.tensor(1, prefix.size),
            "gamma" to mogGamma,
        )
    }

    data class Acoustic(val nextAudio: FloatArray, val codecLatent: FloatArray)
}

private class AudioEmbeddings(model: VoXtreamModel, codes: LongArray) {
    private val width = model.dims.width
    private val levels = codes.size
    val rows = model.graph("audio_embedding", "codes" to codes.tensor()).floats("embeddings")

    fun sum(latent: FloatArray): FloatArray =
        latent.copyOf().also { out ->
            for (level in 0 until levels) {
                for (index in 0 until width) out[index] += rows[level * width + index]
            }
        }
}
