package com.phonetts.app.speech

/** Position in the audio actually heard, which can lag the chunks written to AudioTrack. */
data class SentencePosition(val index: Int, val fraction: Double?)

internal class SentenceFrameIndex {
    private data class Segment(val sentence: Int, val start: Long)

    private val segments = mutableListOf<Segment>()
    var frames = 0L
        private set

    fun append(sentence: Int, outputFrames: Long) {
        if (outputFrames <= 0) return
        if (segments.lastOrNull()?.sentence != sentence) segments.add(Segment(sentence, frames))
        frames += outputFrames
    }

    fun position(played: Long, lastSentenceComplete: Boolean): SentencePosition? {
        if (played !in 0 until frames) return null
        val match = segments.binarySearchBy(played) { it.start }
        val index = if (match >= 0) match else -match - 2
        val segment = segments[index]
        // A streaming engine may still append more audio to the last sentence.
        val end = segments.getOrNull(index + 1)?.start ?: frames.takeIf { lastSentenceComplete }
        return SentencePosition(segment.sentence, end?.let { (played - segment.start).toDouble() / (it - segment.start) })
    }
}
