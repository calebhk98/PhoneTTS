package com.phonetts.app.runtime

import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.audio.texttospeech.TtsStream
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.phonetts.core.runtime.SpeechAudio
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.core.runtime.SpeechTaskRuntime
import com.phonetts.core.runtime.SpeechTaskSession
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** MediaPipe Tasks Audio's complete offline LiteRT-LM Omni pipeline. */
internal class MediaPipeSpeechRuntime(cacheRoot: File) : SpeechTaskRuntime {
    override val id = SpeechTaskRuntime.MEDIAPIPE_ID

    private val cache = File(cacheRoot, "mediapipe-speech")
    private val nativeAvailable by lazy {
        runCatching { System.loadLibrary("mediapipe_tasks_audio_jni") }.isSuccess
    }

    override fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            Process.is64Bit() &&
            "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS &&
            nativeAvailable

    override fun open(
        modelPath: String,
        delegate: SpeechDelegate,
    ): SpeechTaskSession {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isAvailable()) {
            "MediaPipe speech requires an Android 9 or later ARM64 process"
        }
        return createSession(modelPath, delegate)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createSession(
        modelPath: String,
        delegate: SpeechDelegate,
    ): SpeechTaskSession {
        check(cache.isDirectory || cache.mkdirs()) { "Could not create MediaPipe speech cache" }
        val mediaPipeDelegate = when (delegate) {
            SpeechDelegate.CPU -> Delegate.CPU
            SpeechDelegate.GPU -> Delegate.GPU
        }
        val base = BaseOptions.builder().setModelAssetPath(modelPath).setDelegate(mediaPipeDelegate).build()
        return MediaPipeSpeechSession(
            TextToSpeech.create(TextToSpeechOptions(base, cacheDir = cache.absolutePath)),
        )
    }
}

private class MediaPipeSpeechSession(private val tts: TextToSpeech) : SpeechTaskSession {
    private val work = Any()
    private val lifecycle = Any()
    private var activeStream: TtsStream? = null
    private var closed = false

    override val voiceIds: Set<String>
        get() = synchronized(lifecycle) {
            check(!closed) { "MediaPipe speech task is closed" }
            tts.listVoices().filter { it.isDownloaded }.mapTo(mutableSetOf()) { it.voiceId }
        }

    override suspend fun synthesize(text: String, voiceId: String, locale: String?): SpeechAudio =
        suspendCancellableCoroutine { caller ->
            val result = runCatching {
                synchronized(work) {
                    val stream = start(text, voiceId, locale)
                    try {
                        // The callback can run while the worker is blocked in native readNext().
                        caller.invokeOnCancellation { cancel(stream) }
                        drain(stream) { if (!caller.isActive) throw CancellationException() }
                    } finally {
                        synchronized(lifecycle) {
                            activeStream = null
                            stream.close()
                        }
                    }
                }
            }
            caller.resumeWith(result)
        }

    private fun start(text: String, voiceId: String, locale: String?): TtsStream =
        synchronized(lifecycle) {
            check(!closed) { "MediaPipe speech task is closed" }
            tts.openStream(text, SynthesisOptions(voiceId, locale), finishInput = true).also { activeStream = it }
        }

    private fun cancel(stream: TtsStream) {
        synchronized(lifecycle) {
            if (activeStream === stream) stream.cancel()
        }
    }

    override fun close() {
        synchronized(lifecycle) {
            if (closed) return
            closed = true
            activeStream?.cancel()
        }
        synchronized(work) { tts.close() }
    }
}

private fun drain(stream: TtsStream, ensureActive: () -> Unit): SpeechAudio {
    val chunks = mutableListOf<FloatArray>()
    var sampleRate = 0
    var sampleCount = 0
    while (true) {
        ensureActive()
        val chunk = stream.readNext() ?: break
        if (chunk.samples.isEmpty()) continue
        if (sampleRate == 0) sampleRate = chunk.sampleRateHz
        check(chunk.sampleRateHz == sampleRate) { "MediaPipe changed sample rate within an utterance" }
        sampleCount += chunk.samples.size
        chunks.add(chunk.samples)
    }
    val samples = FloatArray(sampleCount)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(samples, offset)
        offset += chunk.size
    }
    return SpeechAudio(samples, sampleRate)
}
