package com.phonetts.engines.voxtream3

import com.phonetts.core.engine.SynthesisChunk
import com.phonetts.engines.voxtream3.VoXtreamModel.Companion.TEMPORAL
import kotlin.random.Random

/** One output stream. PhoneTTS sentence boundaries do not reset any of its model states. */
internal class VoXtreamStream(
    private val model: VoXtreamModel,
    private val phones: PhoneRows,
    prompt: PromptCache,
    rate: Float,
    rng: Random,
) {
    private val spec = model.spec(TEMPORAL)
    private val width = spec.width
    private val length = phones.promptLength
    private val prefill =
        model.graph(
            "prefill",
            "codes" to prompt.delayed(model.config).tensor(2, model.config.codebooks, length),
            "speaker" to (prompt.speaker + FloatArray(model.dims.speakerDim)).tensor(2, model.dims.speakerDim),
            "phones" to phones.prompt().tensor(2, length, width),
        )
    private val speaker = prefill.floats("speaker_projected")
    private val temporal =
        TemporalCache(model.stacks.getValue(TEMPORAL), model.config, interleave(prefill.floats("audio")), length, width)
    private val sampling = FrameSampling(model.config, spec, interpolateRate(model.rates, rate), rng)
    private val pointer = PhonePointer(model.config, phones.lastIndex, length - 1)
    private val acoustic = AcousticFrame(model)
    private val mimi = MimiDecoder(model)
    private var position = 0
    private var previousCode = -1
    private var previousAudio = FloatArray(0)
    private var sentence = 0
    private var pendingSentence = 0
    var finished = false
        private set

    fun next(): SynthesisChunk? {
        check(!finished)
        check(
            position < model.config.maxAudioFrames,
        ) { "VoXtream3 exceeded the maximum audio duration for one request" }
        val output = if (position == 0) temporal.prefill() else temporal.step(audioInput())
        val semantic = sampling.sample(output)
        val hidden = hidden(output)
        val generated = acoustic.generate(semantic.code, hidden)
        val audio = if (previousCode >= 0) mimi.decode(previousCode, generated.codecLatent) else null
        if (audio != null) pointer.observeAudio(position, audio)
        val result = audio?.let { SynthesisChunk(it, pendingSentence) }
        sentence = maxOf(sentence, phones.sentence(pointer.first))
        pendingSentence = sentence
        finished = pointer.finished
        if (!finished && pointer.step(semantic.state, position)) temporal.restart()
        previousCode = semantic.code
        previousAudio = generated.nextAudio
        position++
        return result
    }

    private fun audioInput(): FloatArray =
        phones.pair(pointer.first, pointer.last).apply {
            for (index in indices) this[index] += previousAudio[index % width]
        }

    private fun hidden(output: FloatArray): FloatArray {
        val stride = width + spec.logits
        return FloatArray(2 * width) { i -> output[i / width * stride + spec.logits + i % width] + speaker[i] }
    }

    private fun interleave(audio: FloatArray): FloatArray =
        FloatArray(audio.size) { index ->
            val row = index / width
            val src = (row % 2 * length + row / 2) * width + index % width
            audio[src]
        }
}
