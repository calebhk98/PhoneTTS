package com.phonetts.core.runtime

/** A runtime that owns the complete text-to-PCM task for a self-contained model file. */
interface SpeechTaskRuntime : Runtime {
    fun open(
        modelPath: String,
        delegate: SpeechDelegate,
    ): SpeechTaskSession

    /** Cached runtimes can include the verified installation content in their cache identity. */
    fun open(
        modelPath: String,
        delegate: SpeechDelegate,
        contentFingerprint: String?,
    ): SpeechTaskSession = open(modelPath, delegate)

    override fun createSession(
        modelPath: String,
        options: RuntimeOptions,
    ): InferenceSession = error("$id opens speech tasks, use open()")

    companion object {
        const val MEDIAPIPE_ID = "mediapipe-speech"
    }
}

interface SpeechTaskSession : AutoCloseable {
    val voiceIds: Set<String>

    /** Generate one bounded utterance. Cancellation must stop the underlying task. */
    suspend fun synthesize(
        text: String,
        voiceId: String,
        locale: String?,
    ): SpeechAudio

    override fun close()
}

enum class SpeechDelegate { CPU, GPU }

data class SpeechAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)
