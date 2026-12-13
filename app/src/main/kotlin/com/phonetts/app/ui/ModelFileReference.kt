package com.phonetts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.phonetts.core.download.builtin.BuiltInCatalog
import com.phonetts.core.metrics.SynthesisFailure
import com.phonetts.core.model.ModelProblem

internal data class ModelFileReference(
    val engine: String,
    val rows: List<Pair<String, String>>,
    val copyLabel: String = "Copy $engine file requirements",
) {
    val text: String get() = rows.joinToString("\n") { (label, value) -> "$label\n$value" }
}

internal val modelFileReferences = listOf(
    ModelFileReference("Piper", listOf(
        "Required" to "<voice>.onnx and the matching <voice>.onnx.json for a compatible Piper VITS export.",
        "Alternative" to "A single ONNX graph can use a compatible config.json in place of the matching sidecar.",
        "Compatibility" to "The current runtime expects FP32 graph inputs and compatible phonemizer settings.",
    )),
    ModelFileReference("KittenTTS", listOf(
        "Required" to "A compatible .onnx graph and a marked config.json or kitten_config.json.",
        "NPZ layout" to "voices.npz with a KittenTTS-marked config.",
        "Per-voice layout" to "voices/<name>.bin with a StyleTTS2-marked config. Kitten voice IDs use the expr-voice-* signature.",
        "Unsupported graph" to "The ONNX2 contract in some v0.8 exports differs from the graph this engine runs.",
    )),
    ModelFileReference("Kokoro-82M", listOf(
        "Required" to "A compatible .onnx graph, config.json, tokenizer.json, and voices/<name>.bin.",
        "Tested export" to "The FP32 onnx/model.onnx from onnx-community/Kokoro-82M-v1.0-ONNX.",
    )),
    ModelFileReference("MeloTTS", listOf(
        "Required" to "A compatible .onnx acoustic graph, tokens.txt, lexicon.txt, and Melo/VITS metadata.json for recognition.",
        "Tested layout" to "The sherpa export layout used by MiaoMint/MeloTTS-ONNX.",
    )),
    ModelFileReference("MMS", listOf(
        "Required" to "A compatible VITS .onnx graph, MMS config.json, and vocab.json.",
        "Optional" to "tokenizer_config.json supplies tokenizer settings when present.",
    )),
    ModelFileReference("Supertonic", listOf(
        "Required graphs" to "onnx/duration_predictor.onnx, onnx/text_encoder.onnx, onnx/vector_estimator.onnx, onnx/vocoder.onnx.",
        "Required companions" to "onnx/tts.json, onnx/unicode_indexer.json, and at least one voice_styles/<name>.json.",
    )),
    ModelFileReference("F5-TTS", listOf(
        "Required" to "F5_Preprocess.onnx, F5_Transformer.onnx, F5_Decode.onnx, and vocab.txt.",
        "Reference voices" to "Include matching <name>.reference.wav and <name>.reference.txt files.",
    )),
    ModelFileReference("Kokoro on ExecuTorch", listOf(
        "Required" to "A compatible Kokoro .pte graph, config.json, vocab.json, and voices/<name>.bin.",
        "Runtime" to "Requires the ExecuTorch runtime and the Kokoro export contract.",
    )),
    ModelFileReference("NeuTTS", listOf(
        "Required" to "<model>.gguf, <model>.gguf.json, the codec decoder named in the manifest, and the declared voice reference audio.",
        "Runtime" to "Requires support for the registered GGUF architecture and the corresponding decoder.",
    )),
    ModelFileReference("OuteTTS", listOf(
        "Required" to "<model>.gguf, <model>.gguf.json, the decoder_file named in the manifest, and at least one .speaker.json.",
        "Runtime" to "Requires a supported GGUF architecture and codec decoder.",
    )),
    ModelFileReference("LiteRT", listOf(
        "Recognition" to "A compatible .tflite model with config.json or tokens.txt.",
        "Compatibility" to "The files identify a candidate. The graph must satisfy the runtime’s speech input and output contract.",
    )),
    ModelFileReference("GGUF speech backends", listOf(
        "Required" to "<voice>.gguf and <voice>.gguf.json naming the speech backend.",
        "Compatibility" to "Use an architecture and codec supported by the native backend.",
    )),
    ModelFileReference("CosyVoice3", listOf(
        "Required" to "The cosyvoice3-llm, cosyvoice3-flow, cosyvoice3-hift, and cosyvoice3-voices .gguf files together.",
        "Runtime" to "Requires a build with the native CosyVoice backend.",
    )),
    ModelFileReference("VoXtream3 Q8_0", listOf(
        "Required" to "voxtream3-mobile.json, generator.json, speaking_rate.json, phoneme_vocab.json, config.json, and voxtream_gguf.json.",
        "ONNX graphs" to "phone.onnx, prefill.onnx, audio_embedding.onnx, depth.onnx, mog_input.onnx, mog_output.onnx, mimi_stem.onnx, and mimi_pcm.onnx.",
        "GGUF stacks" to "dep_former-q8_0.gguf, temp_former-q8_0.gguf, mog_head-q8_0.gguf, and mimi_decoder_transformer-q8_0.gguf.",
        "Voices and runtime" to "Include the prepared .vxprompt files named in the manifest. Requires an opt-in ARM64 build.",
    )),
)

internal val recommendedFileReferences by lazy {
    BuiltInCatalog.ALL.map { model ->
        ModelFileReference(
            model.displayName,
            buildList {
                add("Repository and revision" to "${model.repoId} @ ${model.revision}")
                add("Files as installed" to model.files.joinToString("\n") { it.localName })
                model.requiresRuntimeId?.let { add("Required runtime" to it) }
            },
            copyLabel = "Copy ${model.displayName} download list",
        )
    }
}

@Composable
internal fun ReferenceEntry(reference: ModelFileReference) {
    val clipboard = LocalClipboardManager.current
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(reference.engine, style = MaterialTheme.typography.titleSmall)
            reference.rows.forEach { (label, value) ->
                Text(label, style = MaterialTheme.typography.labelLarge)
                Text(value, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    TextButton(onClick = { clipboard.setText(AnnotatedString("${reference.engine}\n${reference.text}")) }) {
        Text(reference.copyLabel)
    }
}

internal fun ModelProblem.troubleshooting(): String = when (this) {
    ModelProblem.UNSUPPORTED_ARCHITECTURE -> "Choose an export with the graph contract expected by the engine."
    ModelProblem.UNSUPPORTED_FORMAT -> "Check whether PhoneTTS has an engine for this export format."
    ModelProblem.RUNTIME_UNAVAILABLE -> "Check runtime availability in your PhoneTTS build or choose another export."
    ModelProblem.MISSING_COMPANIONS -> "Add the companion files from the same revision and variant."
    ModelProblem.INCOMPATIBLE_QUANTIZATION -> "Choose a precision or quantization the engine supports."
    ModelProblem.DOWNLOAD_INCOMPLETE -> "Resume the download or reimport the complete model folder."
    ModelProblem.UNRESOLVED -> "Check the graph and companion files. Assign an engine if you know which export you have."
}

internal fun SynthesisFailure.troubleshooting(): String = when (this) {
    SynthesisFailure.ARCHITECTURE -> ModelProblem.UNSUPPORTED_ARCHITECTURE.troubleshooting()
    SynthesisFailure.COMPATIBILITY -> "Check the engine's runtime, graph format, and precision requirements."
    SynthesisFailure.MISSING_FILES -> ModelProblem.MISSING_COMPANIONS.troubleshooting()
    SynthesisFailure.INITIALIZATION -> "Check the technical error for unreadable or corrupted files, missing companions, and runtime errors."
    SynthesisFailure.LANGUAGE -> "Choose an available language for this speaker or install its language data in Android TTS settings."
    SynthesisFailure.INVALID_AUDIO -> "Check the speaker and input language, then try a short phrase in that language."
    SynthesisFailure.RESOURCE -> "Check available memory and disk space. A smaller model variant may fit."
    SynthesisFailure.GENERATION -> "Check the technical error. For transient errors, try a short phrase in the speaker's language."
}

@Composable
internal fun ModelFileReferenceAction() {
    var opened by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { opened = true }) { Text("Model file requirements") }
    if (opened) AlertDialog(
        onDismissRequest = { opened = false },
        title = { Text("Model file requirements") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                modelFileReferences.forEach { ReferenceEntry(it) }
            }
        },
        confirmButton = { TextButton(onClick = { opened = false }) { Text("Close") } },
    )
}
