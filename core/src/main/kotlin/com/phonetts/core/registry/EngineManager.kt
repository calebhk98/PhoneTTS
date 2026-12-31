package com.phonetts.core.registry

import com.phonetts.core.audio.requirePositionedSpeechPcm
import com.phonetts.core.audio.requireSpeechPcm
import com.phonetts.core.engine.SynthesisChunk
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.engine.synthesizeWithPositions
import com.phonetts.core.metrics.SynthesisContext
import com.phonetts.core.metrics.SynthesisFailure
import com.phonetts.core.metrics.SynthesisOperation
import com.phonetts.core.model.ModelDescriptor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

enum class InferencePhase { QUEUED, LOADING, GENERATING, READY, CANCELLED, FAILED }

/** Owns the engine from load through the last native call, including cancellation cleanup. */
class EngineManager(
    private val registry: EngineRegistry,
    private val trace: (String) -> Unit = {},
    private val prepare: suspend (ModelDescriptor, Boolean) -> ModelDescriptor = { model, _ -> model },
    private val observe: (ModelDescriptor, SynthesisContext, SynthesisFailure?) -> Unit = { _, _, _ -> },
) {
    private val mutex = Mutex()
    private val sequence = AtomicLong()

    @Volatile
    private var current: Pair<ModelDescriptor, VoiceEngine>? = null

    val currentEngine: VoiceEngine? get() = current?.second
    val currentDescriptor: ModelDescriptor? get() = current?.first

    suspend fun switchTo(
        engineId: String,
        descriptor: ModelDescriptor,
    ) {
        mutex.withLock {
            val exact = prepare(descriptor, false)
            currentCoroutineContext().ensureActive()
            load(engineId, exact)
        }
    }

    fun synthesize(
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        onPhase: (InferencePhase) -> Unit = {},
        operation: SynthesisOperation = SynthesisOperation.OTHER,
    ): Flow<FloatArray> =
        synthesisFlow(descriptor, SynthesisContext.of(descriptor, voiceId, operation, params), onPhase, {}) {
            it.synthesize(text, voiceId, params).requireSpeechPcm()
        }

    @Suppress("LongParameterList") // Loading and lifecycle callbacks serve separate reader UI updates.
    fun synthesizeWithPositions(
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        onPhase: (InferencePhase) -> Unit = {},
        operation: SynthesisOperation = SynthesisOperation.OTHER,
        onLoaded: suspend (VoiceEngine) -> Unit = {},
    ): Flow<SynthesisChunk> =
        synthesisFlow(descriptor, SynthesisContext.of(descriptor, voiceId, operation, params), onPhase, onLoaded) {
            it.synthesizeWithPositions(text, voiceId, params).requirePositionedSpeechPcm()
        }

    private fun <T> synthesisFlow(
        descriptor: ModelDescriptor,
        context: SynthesisContext,
        onPhase: (InferencePhase) -> Unit,
        onLoaded: suspend (VoiceEngine) -> Unit,
        source: (VoiceEngine) -> Flow<T>,
    ): Flow<T> =
        flow {
            var engineFailed = false
            observeSynthesis(descriptor, context, onPhase, {}, generationFailed = { engineFailed }) { engine ->
                onLoaded(engine)
                val chunks =
                    flow { emitAll(source(engine)) }.catch { error ->
                        engineFailed = true
                        throw error
                    }
                emitAll(chunks)
            }
        }

    suspend fun <T> withSynthesis(
        descriptor: ModelDescriptor,
        context: SynthesisContext,
        onPhase: (InferencePhase) -> Unit = {},
        onPrepared: (ModelDescriptor) -> Unit = {},
        block: suspend (VoiceEngine) -> T,
    ): T = observeSynthesis(descriptor, context, onPhase, onPrepared, generationFailed = { true }, block)

    private suspend fun <T> observeSynthesis(
        descriptor: ModelDescriptor,
        context: SynthesisContext,
        onPhase: (InferencePhase) -> Unit,
        onPrepared: (ModelDescriptor) -> Unit,
        generationFailed: () -> Boolean,
        block: suspend (VoiceEngine) -> T,
    ): T {
        var generating = false
        var exact = descriptor
        val result =
            runCatching {
                infer(descriptor, context.speaker, { phase ->
                    if (phase == InferencePhase.GENERATING) generating = true
                    onPhase(phase)
                }, isolated = context.operation == SynthesisOperation.BENCHMARK, onPrepared = {
                    exact = it
                    onPrepared(it)
                }, block = block)
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                currentCoroutineContext().ensureActive()
                if (!generating || generationFailed()) {
                    observe(exact, context, SynthesisFailure.classify(error, !generating))
                }
                throw error
            }
        observe(exact, context, null)
        return result
    }

    suspend fun <T> withInference(
        descriptor: ModelDescriptor,
        subject: String,
        onPhase: (InferencePhase) -> Unit = {},
        block: suspend (VoiceEngine) -> T,
    ): T = infer(descriptor, subject, onPhase, isolated = false, onPrepared = {}, block)

    private suspend fun <T> infer(
        descriptor: ModelDescriptor,
        subject: String,
        onPhase: (InferencePhase) -> Unit,
        isolated: Boolean,
        onPrepared: (ModelDescriptor) -> Unit,
        block: suspend (VoiceEngine) -> T,
    ): T {
        val id = sequence.incrementAndGet()

        fun phase(value: InferencePhase) {
            trace("inference ${value.name} operation=$id model=${descriptor.modelId} subject=$subject")
            onPhase(value)
        }
        phase(InferencePhase.QUEUED)
        var entered = false
        try {
            return mutex.withLock {
                entered = true
                runCatching {
                    if (currentDescriptor != descriptor) phase(InferencePhase.LOADING)
                    val exact = prepare(descriptor, isolated)
                    currentCoroutineContext().ensureActive()
                    onPrepared(exact)
                    val engine = load(exact.engineId, exact)
                    try {
                        phase(InferencePhase.GENERATING)
                        val result = block(engine)
                        currentCoroutineContext().ensureActive()
                        phase(InferencePhase.READY)
                        result
                    } finally {
                        if (isolated) unload()
                    }
                }.onFailure {
                    phase(if (it is CancellationException) InferencePhase.CANCELLED else InferencePhase.FAILED)
                }.getOrThrow()
            }
        } catch (cancelled: CancellationException) {
            if (!entered) phase(InferencePhase.CANCELLED)
            throw cancelled
        }
    }

    private suspend fun load(
        engineId: String,
        descriptor: ModelDescriptor,
    ): VoiceEngine {
        val next = registry.get(engineId) ?: error("no engine registered under id '$engineId'")
        if (currentDescriptor == descriptor && currentEngine === next) return next
        unload()
        runCatching {
            next.load(descriptor)
            currentCoroutineContext().ensureActive()
        }.onFailure { failure ->
            runCatching(next::unload).exceptionOrNull()?.let(failure::addSuppressed)
        }.getOrThrow()
        current = descriptor to next
        return next
    }

    suspend fun unloadCurrent() {
        withUnloadedModel { }
    }

    /** Serialize model-file changes with synthesis, including when the target is waiting to load. */
    internal suspend fun <T> withUnloadedModel(
        modelId: String? = null,
        action: (Boolean) -> T,
    ): T =
        mutex.withLock {
            val wasLoaded = current != null && (modelId == null || currentDescriptor?.modelId == modelId)
            if (wasLoaded) unload()
            action(wasLoaded)
        }

    private fun unload() {
        val previous = current
        current = null
        previous?.second?.unload()
    }
}
