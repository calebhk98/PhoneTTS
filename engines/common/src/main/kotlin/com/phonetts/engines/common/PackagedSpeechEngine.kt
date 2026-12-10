package com.phonetts.engines.common

import com.phonetts.core.audio.requireFinitePcm
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.EngineMatch
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.model.Origin
import com.phonetts.core.model.ResourceCost
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.core.runtime.SpeechTaskRuntime
import com.phonetts.core.runtime.SpeechTaskSession
import com.phonetts.core.text.TextChunker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Common engine for pinned single-file speech tasks with the frontend and decoder in the runtime. */
class PackagedSpeechEngine(
    private val context: EngineContext,
    private val spec: PackagedSpeechSpec,
) : VoiceEngine {
    override val id get() = spec.id
    override val displayName get() = spec.name

    private val stateLock = Any()
    private val generation = Mutex()
    private var loaded: LoadedModel? = null

    override fun inspect(bundle: ModelBundle): EngineMatch? =
        spec.match(bundle)?.let { match -> EngineMatch(id, descriptor(bundle, match)) }

    override fun forcedMatch(bundle: ModelBundle): EngineMatch =
        requireNotNull(inspect(bundle)) { "${spec.name} requires exactly one supported, intact model header" }

    override suspend fun load(descriptor: ModelDescriptor) {
        val caller = currentCoroutineContext()
        synchronized(stateLock) {
            caller.ensureActive()
            unload()
            val runtime = context.runtimes.get(SpeechTaskRuntime.MEDIAPIPE_ID) as? SpeechTaskRuntime
            check(runtime?.isAvailable() == true) { "The MediaPipe speech runtime is unavailable on this device" }
            val model = LoadedModel(descriptor, runtime)
            try {
                model.sessionFor(SynthesisParams.DEFAULT)
                caller.ensureActive()
                loaded = model
            } finally {
                if (loaded !== model) model.close()
            }
        }
    }

    override fun unload() {
        synchronized(stateLock) {
            val model = loaded
            loaded = null
            model?.close()
        }
    }

    override fun voices(): List<Voice> = synchronized(stateLock) { loaded?.descriptor?.voices.orEmpty() }

    override fun synthesize(
        text: String,
        voiceId: String,
        params: SynthesisParams,
    ): Flow<FloatArray> {
        val model = synchronized(stateLock) { checkNotNull(loaded) { "$displayName is not loaded" } }
        require(params.speed in model.descriptor.speedRange) { "$displayName has no native speed control" }
        val voice = requireNotNull(model.descriptor.voices.find { it.id == voiceId }) { "Unknown voice '$voiceId'" }
        // The runtime resolves the selected voice's native locale unless the descriptor
        // exposes a separate language choice (independent of the speaker).
        val locale = spec.language?.let { it.choices[params.choiceIndex(it)] }
        return flow {
            // PhoneTTS uses one PCM chunk per sentence for seek, resume and export progress.
            for (sentence in TextChunker.intoSentences(text)) {
                val audio =
                    generation.withLock {
                        val session =
                            synchronized(stateLock) {
                                check(loaded === model) { "$displayName was unloaded" }
                                model.sessionFor(params)
                            }
                        session.synthesize(sentence, voice.id, locale)
                    }
                check(audio.samples.isNotEmpty()) { "$displayName generated no audio" }
                check(audio.sampleRate == model.descriptor.sampleRate) {
                    "$displayName returned ${audio.samples.size} samples at ${audio.sampleRate} Hz " +
                        "for voice ${voice.id}. Expected ${model.descriptor.sampleRate} Hz."
                }
                audio.samples.requireFinitePcm()
                emit(audio.samples)
            }
        }.flowOn(Dispatchers.Default)
    }

    private fun descriptor(
        bundle: ModelBundle,
        match: SpeechBundleMatch,
    ): ModelDescriptor {
        val variant = match.variant
        val delegate =
            ModelParameter(
                id = DELEGATE_ID,
                displayName = "Inference hardware",
                kind = ModelParameter.Kind.CHOICE,
                choices = variant.delegates.map { it.name },
                default = 0f,
            )
        return ModelDescriptor(
            modelId = bundle.id,
            engineId = id,
            displayName = spec.displayName(variant),
            origin = Origin.SIDELOADED,
            sampleRate = spec.sampleRate,
            voices = spec.voices,
            defaultVoiceId = spec.voices.first().id,
            parameters =
                listOfNotNull(
                    spec.language,
                    delegate.takeUnless { it.choices == listOf(SpeechDelegate.CPU.name) },
                ),
            assetPaths = mapOf(MODEL_ASSET to match.path),
            resourceCost = variant.peakRamMebibytes?.let { ResourceCost.peakRamMebibytes(it) } ?: ResourceCost.UNKNOWN,
        )
    }

    private class LoadedModel(
        val descriptor: ModelDescriptor,
        private val runtime: SpeechTaskRuntime,
    ) {
        private var session: SpeechTaskSession? = null
        private var currentDelegate: SpeechDelegate? = null

        fun sessionFor(params: SynthesisParams): SpeechTaskSession {
            val delegate = delegate(params)
            session?.takeIf { currentDelegate == delegate }?.let { return it }
            close()
            val opened = runtime.open(requireAssetPath(descriptor, MODEL_ASSET, descriptor.displayName), delegate)
            return try {
                val availableVoices = opened.voiceIds
                val missingVoices = descriptor.voices.map { it.id }.filterNot(availableVoices::contains)
                check(missingVoices.isEmpty()) {
                    "The bundle is missing embedded voices: ${missingVoices.joinToString()}"
                }
                currentDelegate = delegate
                session = opened
                opened
            } finally {
                if (session !== opened) opened.close()
            }
        }

        private fun delegate(params: SynthesisParams): SpeechDelegate {
            val delegate = descriptor.parameters.singleOrNull { it.id == DELEGATE_ID }
            return delegate?.let { SpeechDelegate.valueOf(it.choices[params.choiceIndex(it)]) } ?: SpeechDelegate.CPU
        }

        fun close() {
            val previous = session
            session = null
            currentDelegate = null
            previous?.close()
        }
    }

    private companion object {
        private const val MODEL_ASSET = "model"
        private const val DELEGATE_ID = "inferenceHardware"
    }
}

private fun SynthesisParams.choiceIndex(parameter: ModelParameter): Int {
    val value = value(parameter.id, parameter.default)
    val index = value.toInt()
    require(
        index.toFloat() == value && index in parameter.choices.indices,
    ) { "Invalid ${parameter.displayName} choice" }
    return index
}
