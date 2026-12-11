package com.phonetts.engines.voxtream3

/** Duration states choose the two phone embeddings read by the next acoustic frame. */
internal class PhonePointer(private val config: GeneratorConfig, private val eos: Int, start: Int) {
    var first: Int = start
        private set
    var last: Int = start
        private set
    var finished = false
        private set
    private var onset: Int? = null
    private val repeats = mutableMapOf<Pair<Int, Int>, Int>()
    private val restarted = mutableSetOf<Int>()
    private var kicks = 0
    private var anchor = -1

    fun observeAudio(
        frame: Int,
        audio: FloatArray,
    ) {
        if (onset == null && hasSpeech(audio)) onset = frame
    }

    /** Returns true when the temporal transformer should restart from the original prompt. */
    fun step(
        state: Int,
        frame: Int,
    ): Boolean {
        val (shift, count) = config.pointerStates.getValue(state)
        var start = last + shift
        val held = repeats.getOrDefault(start to count, 0)
        val release = onset?.let { frame - it >= config.finalHold } == true
        val endHold = start >= eos - 1 && held >= config.finalHold && release
        val stall = !endHold && held > config.repeatLimit
        if (endHold || stall) start++
        recordStall(stall, shift)
        val key = start to count
        repeats[key] = repeats.getOrDefault(key, 0) + 1
        // Feed EOS on one final step so that the closing release still reaches Mimi.
        finished = start >= eos
        first = start.coerceAtMost(eos)
        last = (start + count - 1).coerceAtMost(eos)
        return restartIfStalled()
    }

    private fun recordStall(
        stall: Boolean,
        shift: Int,
    ) {
        if (!stall) {
            if (shift > 0) kicks = 0
            return
        }
        if (kicks == 0) anchor = last
        kicks++
    }

    private fun restartIfStalled(): Boolean {
        if (finished || config.stallKicks <= 0 || kicks < config.stallKicks) return false
        if (!restarted.add(anchor)) return false
        first = anchor
        last = anchor
        repeats.keys.removeAll { it.first >= anchor }
        kicks = 0
        return true
    }
}

// Upstream speech-onset threshold, expressed as mean power (-50 dBFS).
private const val SPEECH_POWER_THRESHOLD = 0.00001

internal fun hasSpeech(pcm: FloatArray): Boolean =
    pcm.isNotEmpty() && pcm.sumOf { it.toDouble() * it } / pcm.size > SPEECH_POWER_THRESHOLD
