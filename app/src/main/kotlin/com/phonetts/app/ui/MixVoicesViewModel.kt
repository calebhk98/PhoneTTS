package com.phonetts.app.ui

import com.phonetts.app.speech.VoicePickerPreview
import com.phonetts.app.ui.pickers.modelPerformance
import com.phonetts.core.metrics.SynthesisContext
import com.phonetts.core.metrics.SynthesisOperation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.diagnostics.recordFailure
import com.phonetts.app.AppGraph
import com.phonetts.app.speech.ReportingSink
import com.phonetts.app.speech.SpeechPlayer
import com.phonetts.core.audio.buffer.GeneratedAudio
import com.phonetts.core.audio.requireSpeechPcm
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.engine.BlendableVoices
import com.phonetts.core.engine.BlendedVoiceSpec
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.speech.SpeechSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drives the "Mix voices" screen (issue #42, model picker added for issue #11). It is a consumer of
 * the same abstractions as the main reader - it never special-cases a model. Which models can even
 * be mixed is DERIVED from [ModelDescriptor.supportsVoiceBlend] across the WHOLE catalog (issue #11:
 * not just whatever the main reader happens to have selected), so this screen offers its own model
 * picker and works even before anything is selected on the main screen. A saved mix is applied to
 * whatever engine the model loads only if that engine implements [BlendableVoices]. So this screen
 * automatically lights up for any future blendable model and stays dark for the rest, with no code
 * change here (rule 5 - no `when(modelType)`).
 *
 * A saved mix is just a [BlendedVoiceSpec] recipe persisted via [AppGraph.blendedVoices]; the
 * in-between embedding is recomputed by the engine from the loaded model each time, so nothing but
 * the two source ids + weight is stored.
 *
 * Playback goes through the shared [player] ([SpeechPlayer]) rather than a private `AudioTrackSink`
 * (mission: three ViewModels each building their own sink meant Home/Compare/Mix could play two
 * audio streams at once) - hitting Preview here barges in on whatever Home or Compare had playing,
 * and vice versa.
 */
class MixVoicesViewModel(
    private val graph: AppGraph,
    initialSelection: ModelDescriptor?,
    private val player: SpeechPlayer = SpeechPlayer.shared,
) : ViewModel() {
    data class UiState(
        // Every currently-registered model that can blend voices - the picker's SSOT list.
        val availableModels: List<ModelDescriptor> = emptyList(),
        val selectedModel: ModelDescriptor? = null,
        val voices: List<Voice> = emptyList(),
        val voiceAId: String? = null,
        val voiceBId: String? = null,
        // Fraction toward voice B in 0..1 (the slider shows it as 0-100%).
        val weight: Float = DEFAULT_WEIGHT,
        val name: String = "",
        val saved: List<BlendedVoiceSpec> = emptyList(),
        val status: String? = null,
        val busy: Boolean = false,
    ) {
        /** Whether a blendable model is selected - derived, never a separately-stored duplicate. */
        val supported: Boolean get() = selectedModel != null
    }

    private val mutableState = MutableStateFlow(initialState(initialSelection))
    val state: StateFlow<UiState> = mutableState.asStateFlow()
    internal val benchmarkRevision = graph.benchmarkHistory.revision
    internal val catalogRevision = graph.catalog.revision
    internal val pickerPreview = VoicePickerPreview(graph, player, viewModelScope)

    internal fun pickerFavorites() = graph.favoritesStore.favoriteVoices().map { it.modelId to it.voiceId }.toSet()
    internal fun togglePickerPreview(modelId: String, voiceId: String) {
        val model = graph.catalog.get(modelId)?.takeIf { it.supportsVoiceBlend } ?: return
        stop()
        pickerPreview.toggle(model, voiceId)
    }

    internal fun voiceStatus(model: ModelDescriptor?) = model?.let {
        val current = graph.catalog.get(model.modelId) ?: return@let null
        graph.benchmarkHistory.modelPerformance(listOf(current), graph.deviceName, graph.synthesisHistory)[model.modelId]
    }

    // The retained preview session, replaced wholesale on every new preview() call - a fresh
    // SpeechSession per preview, exactly as the old per-call BufferedPlayback was (see [stop]).
    private var session: SpeechSession? = null
    private var genJob: Job? = null

    private fun initialState(initialSelection: ModelDescriptor?): UiState {
        val blendable = graph.catalog.list().filter { it.supportsVoiceBlend }
        val model = initialSelection?.takeIf { it.supportsVoiceBlend } ?: blendable.firstOrNull()
        return stateFor(blendable, model)
    }

    private fun stateFor(
        availableModels: List<ModelDescriptor>,
        model: ModelDescriptor?,
    ): UiState {
        if (model == null) return UiState(availableModels = availableModels)
        val voices = model.voices
        return UiState(
            availableModels = availableModels,
            selectedModel = model,
            voices = voices,
            voiceAId = voices.getOrNull(0)?.id,
            voiceBId = voices.getOrNull(1)?.id ?: voices.getOrNull(0)?.id,
            saved = graph.blendedVoices.forModel(model.modelId),
        )
    }

    /** Switch which (blendable) model is being mixed - resets voice picks/preview for the new model. */
    fun selectModel(modelId: String) {
        val model = graph.catalog.get(modelId)?.takeIf { it.supportsVoiceBlend } ?: return
        stop()
        mutableState.update { stateFor(it.availableModels, model) }
    }

    fun setVoiceA(id: String) = mutableState.update { it.copy(voiceAId = id) }

    fun setVoiceB(id: String) = mutableState.update { it.copy(voiceBId = id) }

    fun setWeight(value: Float) =
        mutableState.update { it.copy(weight = value.coerceIn(0f, 1f)) }

    fun setName(value: String) = mutableState.update { it.copy(name = value) }

    /**
     * Persist the current mix as a new selectable voice and apply it to the loaded engine so it is
     * usable immediately. Fails closed (a status message, no save) on missing input.
     */
    fun save() {
        val model = mutableState.value.selectedModel ?: return
        val spec = buildSpec(model) ?: return
        graph.blendedVoices.save(spec)
        applyToEngine(model, spec)
        mutableState.update {
            it.copy(saved = graph.blendedVoices.forModel(model.modelId), status = "Saved \"${spec.name}\" to the Home voice picker", name = "")
        }
    }

    /** Remove a previously saved mix. */
    fun delete(spec: BlendedVoiceSpec) {
        val model = mutableState.value.selectedModel ?: return
        graph.blendedVoices.remove(model.modelId, spec.id)
        mutableState.update { it.copy(saved = graph.blendedVoices.forModel(model.modelId)) }
    }

    /**
     * Preview the current mix end-to-end through the REAL engine and one generation path: load the
     * model, register the blended voice, then synthesize a short phrase and play it. This proves the
     * blend actually renders audio, not just persists.
     */
    fun preview(text: String, sourceVoiceId: String? = null) {
        val model = mutableState.value.selectedModel ?: return
        val spec = if (sourceVoiceId == null) buildSpec(model) ?: return else null
        pickerPreview.stop()
        stop()
        mutableState.update { it.copy(busy = true, status = "Rendering preview…") }
        val phrase = text.ifBlank { PREVIEW_PHRASE }
        val audio = GeneratedAudio()
        // A fresh SpeechSession per preview (never call start() on it - Mix drives generation
        // itself via renderPreview's own collect loop below, straight into the SAME `audio` buffer
        // this session's playback half reads from; see this class's kdoc on why the shared [player]
        // replaces the old private AudioTrackSink).
        val fresh = SpeechSession(viewModelScope, Dispatchers.IO, model.sampleRate, audio)
        session = fresh
        genJob =
            viewModelScope.launch {
                val ok = renderPreview(model, spec, sourceVoiceId, phrase, audio)
                if (session === fresh) mutableState.update { it.copy(busy = false, status = if (ok) null else it.status) }
            }
        val reportingSink =
            ReportingSink(player.sink) { e ->
                val status = graph.durableErrorLog.recordFailure("voice mix", e, FailureContext.PLAYING)
                if (session === fresh) mutableState.update { it.copy(status = status) }
            }
        player.play(fresh, reportingSink)
    }

    fun stop() {
        genJob?.cancel()
        genJob = null
        session?.let { player.stop(it); it.close() }
        session = null
        mutableState.update { it.copy(busy = false) }
    }

    override fun onCleared() {
        pickerPreview.stop()
        stop()
        super.onCleared()
    }

    private suspend fun renderPreview(
        model: ModelDescriptor,
        spec: BlendedVoiceSpec?,
        sourceVoiceId: String?,
        phrase: String,
        audio: GeneratedAudio,
    ): Boolean {
        val result =
            runCatching {
                withContext(Dispatchers.IO) {
                    val params = SynthesisParams(model.parameters.associate { it.id to it.default })
                    val context = SynthesisContext.of(model, sourceVoiceId ?: requireNotNull(spec).id, SynthesisOperation.MIX, params)
                    val observed = if (spec == null) context else context.copy(
                        parameters = context.parameters + mapOf("voiceA" to spec.voiceAId, "voiceB" to spec.voiceBId, "ratio" to spec.weight.toString()),
                        language = model.voices.firstOrNull { it.id == spec.voiceAId }?.language,
                    )
                    graph.engineManager.withSynthesis(model, observed) { engine ->
                        val voiceId = sourceVoiceId ?: run {
                            val blend = engine as? BlendableVoices ?: error("This model cannot blend voices")
                            blend.addBlendedVoice(requireNotNull(spec))?.id ?: error("Pick two of this model's voices")
                        }
                        engine.synthesize(phrase, voiceId, params)
                            .requireSpeechPcm().collect(audio::append)
                    }
                }
            }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    val status = graph.durableErrorLog.persistFailure("voice mix", e, FailureContext.GENERATING, model.displayName)
                    mutableState.update { it.copy(status = status) }
                }
        audio.markComplete()
        return result.isSuccess
    }

    // Apply a saved mix to the engine ONLY if that model is the one currently loaded - otherwise it
    // is applied lazily the next time the model loads (the engine reads it from persistence). No-op
    // if the loaded engine can't blend.
    private fun applyToEngine(
        model: ModelDescriptor,
        spec: BlendedVoiceSpec,
    ) {
        if (graph.engineManager.currentDescriptor?.modelId != model.modelId) return
        (graph.engineManager.currentEngine as? BlendableVoices)?.addBlendedVoice(spec)
    }

    private fun buildSpec(model: ModelDescriptor): BlendedVoiceSpec? {
        val s = mutableState.value
        val aId = s.voiceAId
        val bId = s.voiceBId
        if (aId == null || bId == null) {
            mutableState.update { it.copy(status = "Pick two voices to mix") }
            return null
        }
        val label = s.name.ifBlank { defaultName(s) }
        return BlendedVoiceSpec(
            id = "$BLEND_ID_PREFIX${aId}_${bId}_${(s.weight * PERCENT).toInt()}",
            name = label,
            modelId = model.modelId,
            voiceAId = aId,
            voiceBId = bId,
            weight = s.weight,
        )
    }

    private fun defaultName(s: UiState): String {
        val a = s.voices.firstOrNull { it.id == s.voiceAId }?.name ?: s.voiceAId
        val b = s.voices.firstOrNull { it.id == s.voiceBId }?.name ?: s.voiceBId
        return "$a + $b (${(s.weight * PERCENT).toInt()}%)"
    }

    private companion object {
        const val DEFAULT_WEIGHT = 0.5f
        const val PERCENT = 100
        const val PREVIEW_PHRASE = "This is a preview of the blended voice."
        const val BLEND_ID_PREFIX = "blend_"
    }
}
