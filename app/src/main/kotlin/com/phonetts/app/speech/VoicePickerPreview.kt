package com.phonetts.app.speech

import com.phonetts.app.AppGraph
import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.metrics.BenchmarkProfile
import com.phonetts.core.metrics.SynthesisOperation
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.speech.SpeechSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A short audition owns its buffer and never writes a voice selection. */
internal class VoicePickerPreview(
    private val graph: AppGraph,
    private val player: SpeechPlayer,
    private val scope: CoroutineScope,
) {
    data class State(val voice: Pair<String, String>? = null, val error: String? = null)
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var session: SpeechSession? = null

    fun toggle(model: ModelDescriptor, voiceId: String) {
        val key = model.modelId to voiceId
        val wasActive = state.value.voice == key
        stop()
        if (wasActive || model.voices.none { it.id == voiceId }) return
        val params = SynthesisParams(model.parameters.associate { it.id to it.default })
        val text = BenchmarkProfile.forVoice(model, voiceId, params).text
        val fresh = SpeechSession(scope, Dispatchers.IO, model.sampleRate, GeneratedAudio())
        session = fresh
        mutableState.value = State(voice = key)
        job = scope.launch {
            try {
                fresh.start(graph.engineManager.synthesize(model, voiceId, text, params, operation = SynthesisOperation.PREVIEW))
                player.playToCompletion(fresh)
                fresh.state.value.generationError?.let { throw it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (session === fresh) mutableState.value = State(error = "Could not preview this voice")
            } finally {
                player.stop(fresh)
                fresh.close()
                if (session === fresh) {
                    session = null
                    mutableState.value = mutableState.value.copy(voice = null)
                }
            }
        }
    }

    fun stop() {
        val previous = session
        session = null
        job?.cancel()
        job = null
        previous?.let { player.stop(it); it.close() }
        mutableState.value = State()
    }
}
