package com.phonetts.app.ui

import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.DisposableEffect
import com.phonetts.app.ui.pickers.VoicePickerSheet
import com.phonetts.app.ui.theme.Panel
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import java.text.NumberFormat

/**
 * The "Mix voices" screen (issue #42; model picker added for issue #11): pick which downloaded
 * model to mix, two of its voices, and how far to blend between them, then preview and save the
 * in-between voice. The model choices themselves are DERIVED from
 * [MixVoicesViewModel.UiState.availableModels] (every registered model whose descriptor sets
 * `supportsVoiceBlend`) - no model name appears here as a literal.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun MixVoicesScreen(viewModel: MixVoicesViewModel) {
    val state by viewModel.state.collectAsState()
    val benchmarkRevision by viewModel.benchmarkRevision.collectAsState()
    val catalogRevision by viewModel.catalogRevision.collectAsState()
    val voiceStatus = remember(state.selectedModel, benchmarkRevision, catalogRevision) {
        viewModel.voiceStatus(state.selectedModel)
    }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PhoneTtsLayout.margin),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.availableModels.isEmpty()) {
            Text(
                "No downloaded model can blend voices yet. Models whose voices are continuous " +
                    "embeddings (e.g. Kokoro or KittenTTS) can be mixed here once downloaded.",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            return@Column
        }

        val pickerState = rememberSaveableStateHolder()
        var picker by rememberSaveable { mutableStateOf<String?>(null) }
        val audition by viewModel.pickerPreview.state.collectAsState()
        DisposableEffect(picker) { onDispose { viewModel.pickerPreview.stop() } }
        OutlinedButton(onClick = { picker = "Model" }, enabled = !state.busy) {
            Text(state.selectedModel?.displayName ?: "Choose model")
        }
        picker?.let { target ->
            val modelPicker = target == "Model"
            val models = if (modelPicker) state.availableModels.map { model ->
                model.copy(voices = model.voices.filter { it.id == model.defaultVoiceId })
            } else listOfNotNull(state.selectedModel)
            pickerState.SaveableStateProvider("mix-$target") { VoicePickerSheet(
                models = models,
                selectedModelId = state.selectedModel?.modelId,
                selectedVoiceId = when (target) {
                    "A" -> state.voiceAId
                    "B" -> state.voiceBId
                    else -> state.selectedModel?.defaultVoiceId
                },
                favoritePairs = viewModel.pickerFavorites(),
                onDismiss = { picker = null },
                onPick = { model, voice ->
                    when (target) {
                        "A" -> viewModel.setVoiceA(voice)
                        "B" -> viewModel.setVoiceB(voice)
                        else -> viewModel.selectModel(model)
                    }
                },
                performance = voiceStatus?.let { status -> state.selectedModel?.let { mapOf(it.modelId to status) } }.orEmpty(),
                benchmarkModelPicker = modelPicker,
                previewVoice = audition.voice,
                previewError = audition.error,
                onPreview = viewModel::togglePickerPreview,
            ) }
        }

        Panel {
            SectionHeading("Voice pair")
            OutlinedButton(onClick = { picker = "A" }, enabled = !state.busy) {
                Text("Voice A · ${state.voices.firstOrNull { it.id == state.voiceAId }?.name.orEmpty()}")
            }
            OutlinedButton(onClick = { picker = "B" }, enabled = !state.busy) {
                Text("Voice B · ${state.voices.firstOrNull { it.id == state.voiceBId }?.name.orEmpty()}")
            }
            val percent = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }
            val blend = "A ${percent.format(1.0 - state.weight)} · B ${percent.format(state.weight.toDouble())}"
            Text(blend, style = MaterialTheme.typography.titleSmall)
            Slider(
                value = state.weight,
                onValueChange = viewModel::setWeight,
                modifier = Modifier.semantics { contentDescription = "Voice blend"; stateDescription = blend },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Voice A", style = MaterialTheme.typography.labelMedium)
                Text("Voice B", style = MaterialTheme.typography.labelMedium)
            }
        }

        OutlinedTextField(
            value = state.name,
            onValueChange = viewModel::setName,
            label = { Text("Name (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        var previewText by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(
            value = previewText,
            onValueChange = { previewText = it },
            label = { Text("Preview text") },
            placeholder = { Text("Use the default sample") },
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap)) {
            state.voiceAId?.let { id -> TextButton(onClick = { viewModel.preview(previewText, id) }, enabled = !state.busy) { Text("Preview A") } }
            state.voiceBId?.let { id -> TextButton(onClick = { viewModel.preview(previewText, id) }, enabled = !state.busy) { Text("Preview B") } }
            TextButton(onClick = { viewModel.preview(previewText) }, enabled = !state.busy) { Text("Preview mix") }
            if (state.busy) TextButton(onClick = viewModel::stop) { Text("Stop preview") }
            Button(onClick = viewModel::save, enabled = !state.busy) { Text("Save voice") }
        }

        state.status?.let { Text(it) }

        if (state.saved.isNotEmpty()) {
            SectionHeading("Saved mixes")
            state.saved.forEach { spec ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(spec.name, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    OutlinedButton(onClick = { viewModel.delete(spec) }) { Text("Delete") }
                }
            }
        }
    }
}
