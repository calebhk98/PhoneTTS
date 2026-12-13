package com.phonetts.app.runtime

import android.os.Build
import android.os.Process
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.audio.texttospeech.TtsStream
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.phonetts.app.BuildConfig
import com.phonetts.app.diagnostics.OperationJournal
import com.phonetts.app.diagnostics.nativeMemory
import com.phonetts.app.diagnostics.traceSpeech
import com.phonetts.core.audio.requireFinitePcm
import com.phonetts.core.runtime.SpeechAudio
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.core.runtime.SpeechTaskRuntime
import com.phonetts.core.runtime.SpeechTaskSession
import com.phonetts.core.store.DurableErrorLog
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/** MediaPipe Tasks Audio's complete offline LiteRT-LM Omni pipeline. */
internal class MediaPipeSpeechRuntime(
    cacheRoot: File,
    private val errorLog: DurableErrorLog,
    private val journal: OperationJournal,
) : SpeechTaskRuntime {
    override val id = SpeechTaskRuntime.MEDIAPIPE_ID

    private val cache = File(cacheRoot, "mediapipe-speech")
    private val nativeLoad by lazy {
        runCatching { System.loadLibrary("mediapipe_tasks_audio_jni") }.onFailure { error ->
            errorLog.record(
                System.currentTimeMillis(), id,
                "Could not load MediaPipe ${BuildConfig.MEDIAPIPE_AUDIO_VERSION} JNI on Android ${Build.VERSION.SDK_INT}\n" +
                    error.stackTraceToString(),
            )
        }
    }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.P)
    private fun supportedProcess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            Process.is64Bit() &&
            "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS

    override fun isAvailable(): Boolean = supportedProcess() && nativeLoad.isSuccess

    override fun open(modelPath: String, delegate: SpeechDelegate): SpeechTaskSession =
        open(modelPath, delegate, contentFingerprint = null)

    override fun open(modelPath: String, delegate: SpeechDelegate, contentFingerprint: String?): SpeechTaskSession {
        if (!supportedProcess()) error("MediaPipe speech requires an Android 9 or later ARM64 process")
        nativeLoad.getOrThrow()
        return createSession(modelPath, delegate, contentFingerprint)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createSession(modelPath: String, delegate: SpeechDelegate, contentFingerprint: String?): SpeechTaskSession {
        val diagnostic = SpeechDiagnostic(modelPath, delegate)
        return journal.begin(id, modelPath, "$diagnostic ${nativeMemory()}").use { entry ->
            diagnostic.capture {
                val key = cacheKey(File(modelPath), delegate, contentFingerprint)
                val modelCache = cache.resolve(key)
                check(modelCache.isDirectory || modelCache.mkdirs() || modelCache.isDirectory) {
                    "Could not create MediaPipe speech cache"
                }
                val nativeDelegate = when (delegate) {
                    SpeechDelegate.CPU -> Delegate.CPU
                    SpeechDelegate.GPU -> Delegate.GPU
                }
                val base = BaseOptions.builder().setModelAssetPath(modelPath).setDelegate(nativeDelegate).build()
                val options = TextToSpeechOptions(base, targetBucket = MEDIAPIPE_TARGET_BUCKET, cacheDir = modelCache.absolutePath)
                diagnostic.state = "creating task"
                entry.checkpoint("$diagnostic cache=$key ${nativeMemory()}")
                MediaPipeSpeechSession(TextToSpeech.create(options), modelPath, delegate, journal)
            }
        }
    }

    private fun cacheKey(model: File, delegate: SpeechDelegate, contentFingerprint: String?): String {
        val fileIdentity = contentFingerprint ?: "${model.length()}:${model.lastModified()}"
        val identity = listOf(
            model.canonicalPath, fileIdentity, delegate, MEDIAPIPE_TARGET_BUCKET, BuildConfig.MEDIAPIPE_AUDIO_VERSION,
        ).joinToString("|")
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

private const val MEDIAPIPE_TARGET_BUCKET = 64

private class MediaPipeSpeechSession(
    private val tts: TextToSpeech,
    private val modelPath: String,
    private val delegate: SpeechDelegate,
    private val journal: OperationJournal,
) : SpeechTaskSession {
    private val work = Any()
    private val lifecycle = Any()
    private var activeStream: TtsStream? = null
    private var closed = false
    private var utterance = 0L
    private val voices by lazy {
        val diagnostic = SpeechDiagnostic(modelPath, delegate, state = "listing voices")
        journal.begin("MediaPipe voices", modelPath, diagnostic.toString()).use {
            diagnostic.capture { tts.listVoices().filter { it.isDownloaded }.associateBy { it.voiceId } }
        }
    }

    override val voiceIds: Set<String>
        get() = synchronized(lifecycle) {
            check(!closed) { "MediaPipe speech task is closed" }
            voices.keys
        }

    override suspend fun synthesize(text: String, voiceId: String, locale: String?): SpeechAudio =
        suspendCancellableCoroutine { caller ->
            val diagnostic = SpeechDiagnostic(modelPath, delegate, voiceId, locale)
            val result = runCatching {
                diagnostic.capture {
                    synchronized(work) {
                        if (!caller.isActive) throw CancellationException()
                        val sequence = ++utterance
                        val context = "utterance=$sequence characters=${text.length}"
                        journal.begin("MediaPipe synthesis", modelPath, "$context $diagnostic").use { entry ->
                            val stream = start(text, voiceId, locale, diagnostic, entry, context)
                            stream.useAndRelease {
                                // Keep close and cancellation serialized around the native handle.
                                caller.invokeOnCancellation { runCatching { cancel(stream) }.onFailure { traceSpeech("cancel failed: $it") } }
                                diagnostic.drain(stream, checkpoint = { entry.checkpoint("$context $diagnostic") }) {
                                    if (!caller.isActive) throw CancellationException()
                                }
                            }.also { traceSpeech("$context $diagnostic ${nativeMemory()}") }
                        }
                    }
                }
            }
            caller.resumeWith(result)
        }

    private fun start(
        text: String, voiceId: String, locale: String?, diagnostic: SpeechDiagnostic,
        entry: OperationJournal.Entry, context: String,
    ): TtsStream =
        synchronized(lifecycle) {
            check(!closed) { "MediaPipe speech task is closed" }
            diagnostic.state = "selecting voice"
            val voice = checkNotNull(voices[voiceId]) { "Selected voice '$voiceId' is not embedded in the model" }
            diagnostic.voiceLocale = voice.locale
            diagnostic.state = "opening stream"
            entry.checkpoint("$context $diagnostic ${nativeMemory()}")
            // SDK synthesizeStream starts the same JNI stream with all text and finishInput=true.
            // Let the SDK infer locale from the selected voice when there is no language override.
            tts.openStream(text, SynthesisOptions(voiceId = voiceId, locale = locale), finishInput = true)
                .also { activeStream = it }
        }

    private inline fun <T> TtsStream.useAndRelease(block: () -> T): T {
        // Close and cancellation must share the lifecycle lock, since close destroys the handle.
        val stream = this
        return AutoCloseable {
            synchronized(lifecycle) {
                activeStream = null
                stream.close()
            }
        }.use { block() }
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
        synchronized(work) {
            journal.begin("MediaPipe close", modelPath, "delegate=$delegate ${nativeMemory()}").use { tts.close() }
        }
    }
}

/** Attached to the original exception so the caller's durable record includes the native context. */
private class SpeechDiagnostic(
    private val modelPath: String,
    private val delegate: SpeechDelegate,
    private val voiceId: String? = null,
    private val locale: String? = null,
    var state: String = "initializing",
) {
    var voiceLocale: String? = null
    private var chunksRead = 0
    private var samplesRead = 0
    private var sampleRate = 0
    private var lastChunkFinal: Boolean? = null
    private var termination = "exception before end of stream"

    inline fun <T> capture(block: () -> T): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            error.addSuppressed(IllegalStateException(toString()))
            throw error
        }

    fun drain(stream: TtsStream, checkpoint: () -> Unit, ensureActive: () -> Unit): SpeechAudio {
        val chunks = mutableListOf<FloatArray>()
        state = "reading (finishInput=true)"
        checkpoint()
        while (true) {
            ensureActive()
            val chunk = stream.readNext() ?: break
            accept(chunk, chunks)
            if (chunksRead == 1 || chunksRead % 64 == 0 || chunk.isFinal) checkpoint()
        }
        ensureActive()
        termination = "readNext returned null (JNI exposes no separate terminal status)"
        state = "ended"
        checkpoint()
        check(samplesRead > 0) { "MediaPipe generated no audio for the selected voice" }
        val samples = FloatArray(samplesRead)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, offset)
            offset += chunk.size
        }
        return SpeechAudio(samples, sampleRate)
    }

    private fun accept(chunk: AudioChunk, chunks: MutableList<FloatArray>) {
        chunksRead++
        lastChunkFinal = chunk.isFinal
        if (chunk.samples.isEmpty()) return
        samplesRead = Math.addExact(samplesRead, chunk.samples.size)
        if (sampleRate == 0) sampleRate = chunk.sampleRateHz
        check(chunk.sampleRateHz > 0 && chunk.sampleRateHz == sampleRate) {
            "MediaPipe returned an invalid or changing sample rate (${chunk.sampleRateHz})"
        }
        chunk.samples.requireFinitePcm()
        chunks += chunk.samples
    }

    override fun toString(): String =
        "MediaPipe ${BuildConfig.MEDIAPIPE_AUDIO_VERSION}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.SDK_INT}, " +
            "model=$modelPath, delegate=$delegate, targetBucket=$MEDIAPIPE_TARGET_BUCKET, " +
            "voice=$voiceId, localeOverride=$locale, voiceLocale=$voiceLocale, " +
            "state=$state, chunks=$chunksRead, samples=$samplesRead, sampleRate=$sampleRate, " +
            "lastChunkFinal=$lastChunkFinal, termination=$termination"
}
