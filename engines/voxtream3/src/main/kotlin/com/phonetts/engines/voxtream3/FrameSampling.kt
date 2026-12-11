package com.phonetts.engines.voxtream3

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.random.Random

/** Duration distribution guidance from VoXtream's semantic sampler (upstream MIT). */
internal class FrameSampling(
    private val config: GeneratorConfig,
    private val spec: StackSpec,
    private val rate: RateTarget,
    private val rng: Random,
) {
    private val counts = IntArray(rate.counts.size) { 1 }
    private val target = rate.counts.map { ln(it.toDouble() / rate.counts.sum()) }
    private val history = ArrayDeque<Int>()
    private val audioVocab = config.audioPad + 1
    private val rowWidth = spec.width + spec.logits

    fun sample(output: FloatArray): Semantic {
        val total = counts.sum()
        val durations =
            DoubleArray(counts.size) { state ->
                val start = state * audioVocab
                val conditional = logSumExp(output, start, start + audioVocab)
                val current = ln(counts[state].toDouble() / total)
                (conditional + rate.weight * (target[state] - current)) / config.temperature
            }
        val state = sampleSorted(durations, topP = config.topP.toDouble())
        counts[state]++
        history.addLast(state)
        if (history.size > config.rateFrames) counts[history.removeFirst()]--
        val start = state * audioVocab
        val codes =
            DoubleArray(audioVocab) { index ->
                val cond = output[start + index]
                val uncond = output[rowWidth + start + index]
                ((rate.gamma * cond + (1 - rate.gamma) * uncond) / config.temperature).toDouble()
            }
        return Semantic(state, sampleSorted(codes, limit = config.topK))
    }

    private fun sampleSorted(
        logits: DoubleArray,
        limit: Int = logits.size,
        topP: Double = 1.0,
    ): Int {
        val ordered = logits.indices.sortedByDescending { logits[it] }.take(limit)
        val peak = logits[ordered.first()]
        val weights = DoubleArray(ordered.size) { exp(logits[ordered[it]] - peak) }
        val cutoff = weights.sum() * topP
        var capacity = 0.0
        var keep = 0
        while (keep < weights.size && capacity < cutoff) capacity += weights[keep++]
        check(keep > 0 && capacity.isFinite()) { "Invalid VoXtream3 sampling probabilities" }
        var pick = rng.nextDouble() * capacity
        for (index in 0 until keep) {
            pick -= weights[index]
            if (pick <= 0) return ordered[index]
        }
        return ordered[keep - 1]
    }

    private fun logSumExp(
        values: FloatArray,
        start: Int,
        end: Int,
    ): Double {
        var peak = Float.NEGATIVE_INFINITY
        for (index in start until end) peak = maxOf(peak, values[index])
        var total = 0.0
        for (index in start until end) total += exp((values[index] - peak).toDouble())
        return peak + ln(total)
    }

    data class Semantic(val state: Int, val code: Int)
}

internal fun interpolateRate(
    rates: Map<Float, RateTarget>,
    value: Float,
): RateTarget {
    val low = rates.keys.filter { it <= value }.maxOrNull() ?: rates.keys.min()
    val high = rates.keys.filter { it >= value }.minOrNull() ?: rates.keys.max()
    val a = rates.getValue(low)
    val b = rates.getValue(high)
    if (low == high) return a
    val fraction = (value - low) / (high - low)
    val totalA = a.counts.sum().toFloat()
    val totalB = b.counts.sum().toFloat()

    fun interpolate(
        x: Float,
        y: Float,
    ): Float = x + (y - x) * fraction
    val total = interpolate(totalA, totalB)
    val counts =
        a.counts.zip(
            b.counts,
        ) { x, y -> (total * interpolate(x / totalA, y / totalB)).roundToInt().coerceAtLeast(1) }
    return RateTarget(counts, interpolate(a.weight, b.weight), interpolate(a.gamma, b.gamma))
}
