package com.phonetts.core.download.hf

/** File-tree evidence before a local engine has inspected a bundle. */
enum class RunCompatibility {
    RUNNABLE,
    NEEDS_CONVERSION,
    IMPOSSIBLE,
    CHECK_AFTER_IMPORT,
    UNKNOWN,
}

object HfCompatibility {
    /**
     * True if [files] contains at least one file whose extension a runtime in this app may
     * be able to load. Equivalent to [classify] returning [RunCompatibility.RUNNABLE].
     */
    fun hasRunnableFiles(files: List<HfTreeEntry>): Boolean = classify(files) == RunCompatibility.RUNNABLE

    /**
     * Classify a repo's file tree using [RunCompatibility]. [repoId] (e.g.
     * `mlx-community/Kokoro-82M`) is optional but sharpens Apple detection, since MLX weights ship as
     * `.safetensors` and are otherwise indistinguishable from a convertible PyTorch export by
     * extension alone. Android graphs and LiteRT-LM containers take precedence over Apple signals.
     * LiteRT-LM needs local inspection. Other recognized weights need a compatible export.
     * Unrecognized trees stay unknown.
     */
    fun classify(
        files: List<HfTreeEntry>,
        repoId: String? = null,
    ): RunCompatibility {
        val paths = files.filter { it.isFile }.map { it.path }
        return when {
            hasRunnableWeights(paths) -> RunCompatibility.RUNNABLE
            paths.any { extensionOf(it) == LITERT_LM_EXTENSION } -> RunCompatibility.CHECK_AFTER_IMPORT
            isAppleOnly(paths, repoId) -> RunCompatibility.IMPOSSIBLE
            paths.any { HfDownloadPlan.isEssentialPayload(it) } -> RunCompatibility.NEEDS_CONVERSION
            else -> RunCompatibility.UNKNOWN
        }
    }

    private fun hasRunnableWeights(paths: List<String>): Boolean {
        if (paths.any { extensionOf(it) in ANDROID_GRAPH_EXTENSIONS }) return true
        return hasRunnableGguf(paths)
    }

    // A GGUF is runnable only with either its `.gguf.json` manifest (GgmlTtsEngine) or the full native
    // multi-stage pipeline (CosyVoice2Engine); a bare single `.gguf` is NOT runnable (issue #108).
    private fun hasRunnableGguf(paths: List<String>): Boolean {
        val weights = paths.filter { extensionOf(it) == GGUF_EXTENSION }
        if (weights.isEmpty()) return false
        val fileNames = paths.toSet()
        if (weights.any { "$it.json" in fileNames }) return true
        return NATIVE_GGUF_STAGES.all { stage ->
            paths.any { extensionOf(it) == GGUF_EXTENSION && it.lowercase().contains(stage) }
        }
    }

    // Apple-only: MLX ships as .safetensors (only the .mlx file or repo namespace proves it), and a
    // CoreML .mlpackage/.mlmodelc is a DIRECTORY whose inner files carry other extensions - so both
    // are matched as delimited path/name tokens rather than by a single file extension.
    private fun isAppleOnly(
        paths: List<String>,
        repoId: String?,
    ): Boolean = APPLE_TOKENS.any { token -> mentions(paths, repoId, token) }

    private fun mentions(
        paths: List<String>,
        repoId: String?,
        token: String,
    ): Boolean {
        val haystacks = paths + listOfNotNull(repoId)
        return haystacks.any { token in it.lowercase().split('-', '_', '.', '/', ' ') }
    }

    private fun extensionOf(path: String): String = path.substringAfterLast('.', missingDelimiterValue = "").lowercase()

    private val ANDROID_GRAPH_EXTENSIONS = setOf("onnx", "tflite", "pte")
    private const val GGUF_EXTENSION = "gguf"
    private const val LITERT_LM_EXTENSION = "litertlm"
    private val APPLE_TOKENS = setOf("mlx", "coreml", "mlpackage", "mlmodel", "mlmodelc")

    // The stages the native GGUF pipeline (CosyVoice2Engine) requires all of - its file signature.
    private val NATIVE_GGUF_STAGES = listOf("llm", "flow", "hift", "voices")
}
