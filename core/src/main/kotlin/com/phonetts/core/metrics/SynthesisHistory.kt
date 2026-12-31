package com.phonetts.core.metrics

import com.phonetts.core.audio.InvalidSpeechException
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelProblem
import com.phonetts.core.model.ModelResolutionException
import com.phonetts.core.prefs.PreferenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException

enum class SynthesisOperation { READING, PREVIEW, COMPARISON, MIX, TOURNAMENT, EXPORT, AUTOMATION, BENCHMARK, OTHER }

@Serializable
enum class SynthesisFailure(val label: String) {
    ARCHITECTURE("Unsupported architecture"),
    COMPATIBILITY("Runtime or format unsupported"),
    MISSING_FILES("Missing files"),
    INITIALIZATION("Engine initialization failed"),
    LANGUAGE("Language or locale unavailable"),
    INVALID_AUDIO("Invalid audio"),
    RESOURCE("Resource failure"),
    GENERATION("Synthesis failed"),
    ;

    companion object {
        private const val MAX_CAUSE_DEPTH = 12

        fun classify(
            error: Throwable,
            loading: Boolean,
        ): SynthesisFailure {
            val causes = generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
            val problem = causes.filterIsInstance<ModelResolutionException>().firstOrNull()?.problem
            val incompatible =
                setOf(
                    ModelProblem.UNSUPPORTED_FORMAT,
                    ModelProblem.RUNTIME_UNAVAILABLE,
                    ModelProblem.INCOMPATIBLE_QUANTIZATION,
                )
            val missing = setOf(ModelProblem.MISSING_COMPANIONS, ModelProblem.DOWNLOAD_INCOMPLETE)
            val missingFile = causes.any { it is FileNotFoundException }
            return when {
                problem == ModelProblem.UNSUPPORTED_ARCHITECTURE -> ARCHITECTURE
                problem in incompatible -> COMPATIBILITY
                problem in missing || missingFile -> MISSING_FILES
                causes.any { it is UnsupportedSynthesisLanguageException } -> LANGUAGE
                causes.any { it is InvalidSpeechException } -> INVALID_AUDIO
                causes.any { it is OutOfMemoryError } -> RESOURCE
                loading -> INITIALIZATION
                else -> GENERATION
            }
        }
    }
}

class UnsupportedSynthesisLanguageException(message: String) : IllegalStateException(message)

data class SynthesisContext(
    val speaker: String,
    val operation: SynthesisOperation,
    val parameters: Map<String, String>,
    val language: String?,
    val profile: String? = null,
) {
    companion object {
        fun of(
            model: ModelDescriptor,
            speaker: String,
            operation: SynthesisOperation,
            params: SynthesisParams,
        ): SynthesisContext {
            val settings =
                model.parameters.associate { parameter ->
                    val value = params.value(parameter.id, parameter.default)
                    parameter.id to (parameter.choices.getOrNull(value.toInt()) ?: value.toString())
                }
            val voice = model.voices.firstOrNull { it.id == speaker && it.languageKnown }
            val language = settings["language"] ?: voice?.language
            return SynthesisContext(speaker, operation, settings, language?.takeUnless { it.isBlank() || it == "und" })
        }
    }
}

@Serializable
data class SynthesisObservation(
    val installation: String,
    val modelId: String,
    val variant: String?,
    val speaker: String,
    val operation: String,
    val parameters: Map<String, String>,
    val language: String?,
    val timestampMillis: Long,
    val failure: SynthesisFailure?,
    val profile: String? = null,
)

data class SynthesisEvidence(
    val latestSuccess: SynthesisObservation? = null,
    val latestFailure: SynthesisObservation? = null,
    val latestFailed: Boolean = false,
) {
    val working: Boolean get() = latestSuccess != null
}

/** Persists the latest success and failure per speaker and configuration, without retaining input text. */
class SynthesisHistory(
    private val store: PreferenceStore,
    private val onChange: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Synchronized
    fun record(
        model: ModelDescriptor,
        context: SynthesisContext,
        failure: SynthesisFailure?,
    ) {
        val installation = ModelBenchmark.installationKey(model)
        val key = key(installation, context.speaker)
        val observation =
            SynthesisObservation(
                installation, model.modelId, model.source?.variant, context.speaker,
                context.operation.name, context.parameters, context.language, now(), failure, context.profile,
            )
        val previous = read(key)
        val latest =
            previous.filterNot {
                it.parameters == observation.parameters && it.language == observation.language &&
                    it.operation == observation.operation && it.profile == observation.profile &&
                    (it.failure == null) == (failure == null)
            } + observation
        // Keep recent observations and independently retain a last success and last failure.
        val recent = latest.takeLast(MAX_RECENT_OBSERVATIONS)
        val retained =
            listOfNotNull(latest.lastOrNull { it.failure == null }, latest.lastOrNull { it.failure != null })
                .filterNot { it in recent } + recent
        store.putString(key, Json.encodeToString(retained))
        onChange()
    }

    @Synchronized
    fun evidence(
        model: ModelDescriptor,
        speaker: String,
    ): SynthesisEvidence {
        val observations = read(key(ModelBenchmark.installationKey(model), speaker))
        return SynthesisEvidence(
            observations.lastOrNull { it.failure == null },
            observations.lastOrNull { it.failure != null },
            observations.lastOrNull()?.failure != null,
        )
    }

    private fun read(key: String): List<SynthesisObservation> =
        store.getString(key)?.let {
            runCatching { Json.decodeFromString<List<SynthesisObservation>>(it) }.getOrNull()
        }.orEmpty()

    private fun key(
        installation: String,
        speaker: String,
    ) = "synthesis_history." + ModelBenchmark.digest(listOf(installation, speaker))
}

private const val MAX_RECENT_OBSERVATIONS = 64
