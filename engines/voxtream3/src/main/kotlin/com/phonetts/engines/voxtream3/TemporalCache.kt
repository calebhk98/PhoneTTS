package com.phonetts.engines.voxtream3

import kotlin.math.exp
import kotlin.math.roundToInt

/** Preserves the acoustic prompt and the latest generated embeddings when the KV window fills. */
internal class TemporalCache(
    private val stack: LlamaStack,
    private val config: GeneratorConfig,
    private val prompt: FloatArray,
    private val promptLength: Int,
    private val width: Int,
) {
    private val copies = (exp(config.promptBias).roundToInt() - 1).coerceAtLeast(0)
    private val tailLimit = minOf(config.temporalWindow / config.tailDivisor, config.temporalWindow - promptLength - 1)
    private val tail = ArrayDeque<FloatArray>()
    private var local = promptLength
    private var generated = 0
    private var restartPending = false

    fun prefill(): FloatArray {
        stack.reset()
        if (config.biasStartFrame != 0) return stack.decode(prompt, 0, 2, 2)
        val result = stack.decode(prompt, 0, 2, 2)
        if (copies > 0) {
            stack.savePromptCopies(copies, 2)
            stack.applyPromptBias(promptLength, copies, 2)
        }
        return result
    }

    fun step(input: FloatArray): FloatArray {
        val activatingBias = copies > 0 && generated == config.biasStartFrame
        if (local >= config.temporalWindow || restartPending || activatingBias) rebuild()
        val output = stack.decode(input, local++, 2, 2)
        tail.addLast(input)
        if (tail.size > tailLimit) tail.removeFirst()
        generated++
        return output
    }

    fun restart() {
        tail.clear()
        restartPending = true
    }

    private fun rebuild() {
        stack.reset()
        stack.decode(prompt, 0, 2, 0)
        local = promptLength
        val oldCount = (config.biasStartFrame - (generated - tail.size)).coerceIn(0, tail.size)
        // Preserve the original per-frame bias schedule when the tail straddles the activation point.
        if (copies == 0 || generated < config.biasStartFrame) {
            appendTail(0, tail.size)
        } else {
            stack.savePromptCopies(copies, 2)
            appendTail(0, oldCount)
            stack.applyPromptBias(promptLength, copies, 2)
            appendTail(oldCount, tail.size)
        }
        restartPending = false
    }

    private fun appendTail(
        from: Int,
        until: Int,
    ) {
        if (from == until) return
        val inputs = FloatArray((until - from) * width * 2)
        for (index in from until until) tail[index].copyInto(inputs, (index - from) * width * 2)
        stack.decode(inputs, local, 2, 0)
        local += until - from
    }
}
