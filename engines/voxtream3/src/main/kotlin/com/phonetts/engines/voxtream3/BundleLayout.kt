package com.phonetts.engines.voxtream3

import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.model.Origin
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

internal const val ENGINE_ID = "voxtream3"
internal const val DISPLAY_NAME = "VoXtream3 Q8_0"
internal const val MOBILE_MANIFEST = "voxtream3-mobile.json"
private const val RELEASE = "80b7ba4b2f63a97942408ba07ededdefe1b30f6b"

@Serializable
internal data class BundleLayout(
    val version: Int,
    val release: String,
    val voices: List<CachedVoice>,
    val codec: CodecState,
    val rate: Float,
) {
    fun files(): Set<String> = REQUIRED_FILES + voices.map { "${it.id}.vxprompt" }

    fun descriptor(bundle: ModelBundle): ModelDescriptor {
        val settings = decode<GeneratorConfig>(checkNotNull(bundle.sideFile(GENERATOR)))
        val rates = decode<Map<Float, RateTarget>>(checkNotNull(bundle.sideFile(RATES)))
        val range = rates.keys.min() / rate..rates.keys.max() / rate
        val root = checkNotNull(bundle.rootPath)
        return ModelDescriptor(
            modelId = bundle.id,
            engineId = ENGINE_ID,
            displayName = DISPLAY_NAME,
            origin = Origin.SIDELOADED,
            sampleRate = settings.sampleRate,
            voices = voices.map { Voice(it.id, it.name, it.language) },
            defaultVoiceId = voices.first().id,
            parameters = listOf(ModelParameter.speed(range)),
            assetPaths = files().associateWith { File(root, it).absolutePath },
        )
    }

    companion object {
        const val GENERATOR = "generator.json"
        const val RATES = "speaking_rate.json"
        const val VOCAB = "phoneme_vocab.json"
        const val MODEL = "config.json"
        const val GGUF = "voxtream_gguf.json"
        val graphs =
            setOf("phone", "prefill", "audio_embedding", "depth", "mog_input", "mog_output", "mimi_stem", "mimi_pcm")
        val stacks = setOf("dep_former", "temp_former", "mog_head", "mimi_decoder_transformer")
        private val REQUIRED_FILES =
            setOf(MOBILE_MANIFEST, GENERATOR, RATES, VOCAB, MODEL, GGUF) +
                graphs.map { "$it.onnx" } + stacks.map { "$it-q8_0.gguf" }
        private val voiceId = Regex("[a-z0-9][a-z0-9_-]{0,63}")

        fun read(bundle: ModelBundle): BundleLayout? {
            val raw = bundle.sideFile(MOBILE_MANIFEST) ?: return null
            val layout = decode<BundleLayout>(raw)
            require(layout.version == 1 && layout.release == RELEASE)
            require(layout.rate.isFinite() && layout.rate > 0)
            require(layout.voices.isNotEmpty() && layout.voices.distinctBy { it.id }.size == layout.voices.size)
            require(layout.voices.all { voiceId.matches(it.id) && it.name.isNotBlank() && it.language == "en" })
            require(layout.codec.stem in 1..MAX_CODEC_STATE && layout.codec.pcm in 1..MAX_CODEC_STATE)
            require(bundle.fileNames.containsAll(layout.files()))
            val gguf = decode<GgufConfig>(checkNotNull(bundle.sideFile(GGUF)))
            require(gguf.files == stacks.associateWith { "$it-q8_0.gguf" } && gguf.stacks.keys == stacks)
            return layout
        }

        private const val MAX_CODEC_STATE = 1_000_000
    }
}

@Serializable
internal data class CachedVoice(val id: String, val name: String, val language: String)

@Serializable
internal data class CodecState(val stem: Int, val pcm: Int)

@Serializable
internal data class GeneratorConfig(
    @SerialName("mimi_sr") val sampleRate: Int,
    @SerialName("mimi_frame_ms") val frameMs: Int,
    @SerialName("mimi_vocab_size") val codecVocab: Int,
    @SerialName("audio_pad_token") val audioPad: Int,
    @SerialName("num_codebooks") val codebooks: Int,
    @SerialName("max_prompt_sec") val maxPromptSeconds: Float,
    @SerialName("max_phone_tokens") val maxPhoneTokens: Int,
    @SerialName("max_audio_length_ms") val maxAudioMs: Int,
    @SerialName("audio_window_size") val temporalWindow: Int,
    @SerialName("prompt_attention_bias") val promptBias: Float,
    @SerialName("prompt_attention_bias_start_sec") val biasStartSec: Float,
    @SerialName("sink_tail_window_divisor") val tailDivisor: Int,
    @SerialName("spk_rate_window_sec") val rateWindow: Float,
    @SerialName("cfg_ac_gamma") val depthGamma: Float,
    @SerialName("mog_cfg_gamma") val mogGamma: Float,
    @SerialName("phoneme_index_map") val pointerStates: Map<Int, List<Int>>,
    @SerialName("frame_repeat_counter") val repeatLimit: Int,
    @SerialName("final_phone_hold_frames") val finalHold: Int,
    @SerialName("stall_kicks") val stallKicks: Int,
    @SerialName("start_retry_frames") val retryFrames: Int,
    @SerialName("start_retry_attempts") val retryAttempts: Int,
    @SerialName("start_lead_in_frames") val leadIn: Int,
    @SerialName("temperature") val temperature: Float,
    @SerialName("topk") val topK: Int,
    @SerialName("top_p") val topP: Float,
) {
    val maxPromptFrames get() = (maxPromptSeconds * MILLIS / frameMs).toInt()
    val maxAudioFrames get() = maxAudioMs / frameMs
    val biasStartFrame get() = (biasStartSec * MILLIS / frameMs).toInt()
    val rateFrames get() = (rateWindow * MILLIS / frameMs).toInt()
    val pcmSamples get() = sampleRate * frameMs / MILLIS

    companion object {
        const val MILLIS = 1000
    }
}

@Serializable
internal data class ModelConfig(
    @SerialName("embedding_dim") val width: Int,
    @SerialName("spk_embedding_dim") val speakerDim: Int,
    @SerialName("phone_window_size") val phoneWindow: Int,
    @SerialName("max_look_ahead") val lookAhead: Int,
    @SerialName("mog_latent_dim") val latentDim: Int,
    @SerialName("mog_ar_levels") val depthSteps: Int,
    val languages: List<String>,
)

@Serializable
internal data class GgufConfig(val files: Map<String, String>, val stacks: Map<String, StackSpec>)

@Serializable
internal data class StackSpec(
    @SerialName("embed_dim") val width: Int,
    @SerialName("n_logits") val logits: Int = 0,
    @SerialName("input_scale") val inputScale: Float = 1f,
    @SerialName("head_dim") val headWidth: Int = 0,
    @SerialName("mean_scale") val meanScale: Float = 0f,
    val shift: Float = 0f,
    val context: Int = 0,
)

@Serializable
internal data class RateTarget(
    @SerialName("duration_state") val counts: List<Int>,
    val weight: Float,
    @SerialName("cfg_gamma") val gamma: Float,
)

private val json = Json { ignoreUnknownKeys = true }

internal inline fun <reified T> decode(text: String): T = json.decodeFromString(text)
