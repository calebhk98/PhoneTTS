package com.phonetts.engines.voxtream3

import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.runtime.InferenceSession
import com.phonetts.core.runtime.Runtime
import com.phonetts.core.runtime.RuntimeOptions
import com.phonetts.core.runtime.Tensor
import com.phonetts.core.text.SegmentedPhonemizer
import java.io.File
import kotlin.math.exp
import kotlin.math.roundToInt

/** Model-lifetime weights and inference contexts. Speaking state lives in [VoXtreamStream]. */
internal class VoXtreamModel(
    val descriptor: ModelDescriptor,
    runtime: Runtime,
    phonemizer: SegmentedPhonemizer,
) : AutoCloseable {
    val layout = decode<BundleLayout>(asset(MOBILE_MANIFEST).readText())
    val config = decode<GeneratorConfig>(asset(BundleLayout.GENERATOR).readText())
    val dims = decode<ModelConfig>(asset(BundleLayout.MODEL).readText())
    val rates = decode<Map<Float, RateTarget>>(asset(BundleLayout.RATES).readText())
    val frontend = VoXtreamFrontend(decode(asset(BundleLayout.VOCAB).readText()), phonemizer)
    private val stackSpecs = decode<GgufConfig>(asset(BundleLayout.GGUF).readText()).stacks
    private val handles = mutableListOf<AutoCloseable>()
    private val threads = java.lang.Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
    private val graphs = mutableMapOf<String, InferenceSession>()
    val stacks: Map<String, LlamaStack> =
        runCatching {
            require(config.sampleRate == descriptor.sampleRate && config.codebooks > dims.depthSteps)
            for (name in BundleLayout.graphs) {
                val session = runtime.createSession(asset("$name.onnx").path, RuntimeOptions(threads))
                handles.add(session)
                graphs[name] = session
            }
            BundleLayout.stacks.associateWith(::openStack)
        }.onFailure { failure ->
            handles.asReversed().forEach { handle -> runCatching { handle.close() }.onFailure(failure::addSuppressed) }
        }.getOrThrow()

    private fun openStack(name: String): LlamaStack {
        val spec = spec(name)
        val options = stackOptions(name, spec)
        val handle =
            LlamaNative.open(
                asset("$name-q8_0.gguf").path,
                intArrayOf(options.width, options.cells, options.rows, options.sequences, threads),
                options.embeddings,
                options.flash,
            )
        check(handle != 0L)
        return LlamaStack(handle).also(handles::add)
    }

    private fun stackOptions(
        name: String,
        spec: StackSpec,
    ): StackOptions =
        when (name) {
            TEMPORAL -> {
                val copies = (exp(config.promptBias).roundToInt() - 1).coerceAtLeast(0)
                val positions = config.temporalWindow * CFG_STREAMS
                val cells = positions + config.maxPromptFrames.plus(1) * copies * CFG_STREAMS
                StackOptions(spec.width, cells, positions, (copies + 1) * CFG_STREAMS)
            }
            DEPTH -> StackOptions(spec.width, SMALL_CONTEXT, CFG_STREAMS * 2, CFG_STREAMS)
            MOG -> StackOptions(spec.width, SMALL_CONTEXT, CFG_STREAMS, 1, embeddings = true, flash = false)
            else ->
                StackOptions(
                    spec.width + spec.headWidth,
                    spec.context + SMALL_CONTEXT,
                    MIMI_ROWS,
                    1,
                    embeddings = true,
                )
        }

    fun spec(name: String): StackSpec = stackSpecs.getValue(name)

    fun graph(
        name: String,
        vararg inputs: Pair<String, Tensor>,
    ): Map<String, Tensor> = graphs.getValue(name).run(mapOf(*inputs))

    fun prompt(voiceId: String): PromptCache = PromptCache.read(asset("$voiceId.vxprompt"), config, dims.speakerDim)

    private fun asset(name: String): File = File(descriptor.assetPaths.getValue(name))

    override fun close() {
        val failures = handles.asReversed().mapNotNull { runCatching { it.close() }.exceptionOrNull() }
        handles.clear()
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private data class StackOptions(
        val width: Int,
        val cells: Int,
        val rows: Int,
        val sequences: Int,
        val embeddings: Boolean = false,
        val flash: Boolean = true,
    )

    companion object {
        const val CFG_STREAMS = 2
        const val MIMI_ROWS = 2
        const val TEMPORAL = "temp_former"
        const val DEPTH = "dep_former"
        const val MOG = "mog_head"
        const val MIMI = "mimi_decoder_transformer"
        private const val SMALL_CONTEXT = 64
    }
}

internal fun FloatArray.tensor(vararg shape: Int): Tensor =
    if (shape.isEmpty()) Tensor.floats(this) else Tensor.floats(this, shape)

internal fun LongArray.tensor(vararg shape: Int): Tensor =
    if (shape.isEmpty()) Tensor.longs(this) else Tensor.longs(this, shape)

internal fun Map<String, Tensor>.floats(output: String): FloatArray = getValue(output).asFloats()
