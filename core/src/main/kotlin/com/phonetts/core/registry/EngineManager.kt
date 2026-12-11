package com.phonetts.core.registry

import com.phonetts.core.engine.SynthesisChunk
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.VoiceEngine
import com.phonetts.core.engine.synthesizeWithPositions
import com.phonetts.core.model.ModelDescriptor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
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
        mutex.withLock { load(engineId, descriptor) }
    }

    fun synthesize(
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        onPhase: (InferencePhase) -> Unit = {},
        onLoaded: suspend (VoiceEngine) -> Unit = {},
    ): Flow<FloatArray> =
        flow {
            withInference(descriptor, voiceId, onPhase) { engine ->
                onLoaded(engine)
                emitAll(engine.synthesize(text, voiceId, params))
            }
        }

    fun synthesizeWithPositions(
        descriptor: ModelDescriptor,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        onPhase: (InferencePhase) -> Unit = {},
        onLoaded: suspend (VoiceEngine) -> Unit = {},
    ): Flow<SynthesisChunk> =
        flow {
            withInference(descriptor, voiceId, onPhase) { engine ->
                onLoaded(engine)
                emitAll(engine.synthesizeWithPositions(text, voiceId, params))
            }
        }

    suspend fun <T> withInference(
        descriptor: ModelDescriptor,
        subject: String,
        onPhase: (InferencePhase) -> Unit = {},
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
                    val engine = load(descriptor.engineId, descriptor)
                    phase(InferencePhase.GENERATING)
                    val result = block(engine)
                    currentCoroutineContext().ensureActive()
                    phase(InferencePhase.READY)
                    result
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
