package com.phonetts.engines.voxtream3

import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.EngineMatch
import com.phonetts.core.engine.EngineProvider
import com.phonetts.core.engine.SynthesisChunk
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.text.SegmentedPhonemizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random

class VoXtream3Provider : EngineProvider {
    override val engineId: String = ENGINE_ID

    override fun create(context: EngineContext): VoiceEngine = VoXtream3Engine(context)
}

internal class VoXtream3Engine(private val context: EngineContext) : VoiceEngine {
    override val id = ENGINE_ID
    override val displayName = DISPLAY_NAME
    private val activeStream = Mutex()
    private val nativeLock = Any()
    private var loaded: VoXtreamModel? = null

    override fun inspect(bundle: ModelBundle): EngineMatch? =
        if (!bundle.hasFile(MOBILE_MANIFEST)) null else runCatching { forcedMatch(bundle) }.getOrNull()

    override fun forcedMatch(bundle: ModelBundle): EngineMatch =
        EngineMatch(
            id,
            requireNotNull(BundleLayout.read(bundle)) {
                "VoXtream3 requires a complete, prepared Q8_0 mobile bundle"
            }.descriptor(bundle),
        )

    override suspend fun load(descriptor: ModelDescriptor) {
        var opened: VoXtreamModel? = null
        try {
            withContext(Dispatchers.IO) {
                val phonemizer = context.phonemizer as? SegmentedPhonemizer
                check(phonemizer?.canSegment == true) { "VoXtream3 requires a working eSpeak NG phonemizer" }
                check(LlamaNative.available) { "VoXtream3 requires the ARM64 native bridge" }
                val runtime = checkNotNull(context.runtimes.get("onnx")) { "VoXtream3 requires ONNX Runtime" }
                check(runtime.isAvailable()) { "VoXtream3 could not start ONNX Runtime" }
                synchronized(nativeLock) {
                    unload()
                    loaded = VoXtreamModel(descriptor, runtime, phonemizer).also { opened = it }
                }
            }
        } catch (cancellation: CancellationException) {
            synchronized(nativeLock) {
                if (opened != null && loaded === opened) {
                    runCatching { unload() }.onFailure(cancellation::addSuppressed)
                }
            }
            throw cancellation
        }
    }

    override fun unload() {
        synchronized(nativeLock) {
            val model = loaded
            loaded = null
            model?.close()
        }
    }

    override fun voices(): List<Voice> = synchronized(nativeLock) { loaded?.descriptor?.voices.orEmpty() }

    override fun synthesize(
        text: String,
        voiceId: String,
        params: SynthesisParams,
    ): Flow<FloatArray> = synthesizeWithPositions(text, voiceId, params).map { it.samples }

    override fun synthesizeWithPositions(
        text: String,
        voiceId: String,
        params: SynthesisParams,
    ): Flow<SynthesisChunk> =
        flow {
            if (text.isBlank()) return@flow
            activeStream.withLock {
                val model = synchronized(nativeLock) { checkNotNull(loaded) { "VoXtream3 is not loaded" } }
                val controls = model.descriptor
                require(params.speed in controls.speedRange) { "Speed must be in ${controls.speedRange}" }
                val voice = controls.voices.firstOrNull { it.id == voiceId } ?: error("Unknown voice '$voiceId'")
                val phones = model.frontend.encode(text, voice.language)
                if (phones.isEmpty()) return@withLock
                val prompt = model.prompt(voiceId)
                require(
                    phones.size + prompt.frames + 2 <= model.config.maxPhoneTokens,
                ) { "Text exceeds the VoXtream3 phoneme limit" }
                val rows = PhoneRows(model, prompt.frames + 1, phones, voice.language)
                val (stream, frames) = opening(model, rows, prompt, params.speed * model.layout.rate)
                frames.forEach { emit(it) }
                while (!stream.finished) {
                    currentCoroutineContext().ensureActive()
                    step(model, stream)?.let { emit(it) }
                }
            }
        }.flowOn(Dispatchers.Default)

    private suspend fun opening(
        model: VoXtreamModel,
        rows: PhoneRows,
        prompt: PromptCache,
        rate: Float,
    ): Pair<VoXtreamStream, List<SynthesisChunk>> {
        repeat(model.config.retryAttempts + 1) {
            currentCoroutineContext().ensureActive()
            val stream =
                synchronized(nativeLock) {
                    check(loaded === model) { "VoXtream3 model changed during synthesis" }
                    VoXtreamStream(model, rows, prompt, rate, Random.Default)
                }
            val audio = audibleOpening(model, stream)
            if (audio != null) return stream to audio
        }
        error("VoXtream3 did not generate audible speech")
    }

    private suspend fun audibleOpening(
        model: VoXtreamModel,
        stream: VoXtreamStream,
    ): List<SynthesisChunk>? {
        val audio = mutableListOf<SynthesisChunk>()
        while (!stream.finished && audio.size < model.config.retryFrames) {
            currentCoroutineContext().ensureActive()
            val frame = step(model, stream) ?: continue
            audio += frame
            if (hasSpeech(frame.samples)) return audio.takeLast(model.config.leadIn + 1)
        }
        return null
    }

    private fun step(
        model: VoXtreamModel,
        stream: VoXtreamStream,
    ): SynthesisChunk? =
        synchronized(nativeLock) {
            check(loaded === model) { "VoXtream3 model changed during synthesis" }
            stream.next()
        }
}
