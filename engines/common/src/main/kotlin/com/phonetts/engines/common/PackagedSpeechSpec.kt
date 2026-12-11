package com.phonetts.engines.common

import com.phonetts.core.download.Sha256Verifier
import com.phonetts.core.download.builtin.BuiltInFile
import com.phonetts.core.download.builtin.BuiltInModel
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.EngineProvider
import com.phonetts.core.engine.Voice
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelParameter
import com.phonetts.core.runtime.SpeechDelegate
import com.phonetts.core.runtime.SpeechTaskRuntime
import java.io.DataInputStream
import java.io.File
import java.io.IOException

/** A pinned export's descriptor facts and small, bounded recognition fingerprint. */
data class PackagedSpeechVariant(
    val name: String,
    val sizeBytes: Long,
    val headerSha256: String,
    val delegates: List<SpeechDelegate> = listOf(SpeechDelegate.CPU),
    val peakRamMebibytes: Long? = null,
    val download: SpeechFilePin? = null,
)

data class SpeechFilePin(
    val repoId: String,
    val revision: String,
    val filename: String,
    val sha256: String,
)

data class PackagedSpeechSpec(
    val id: String,
    val name: String,
    val sampleRate: Int,
    val voices: List<Voice>,
    val variants: List<PackagedSpeechVariant>,
    val language: ModelParameter? = null,
    val allowExplicitVoiceLocale: Boolean = false,
) {
    internal fun displayName(variant: PackagedSpeechVariant): String = "$name (${variant.name})"

    /** The model header identifies the export even if the user renamed the file. */
    internal fun match(bundle: ModelBundle): SpeechBundleMatch? {
        val root = bundle.rootPath ?: return null
        return bundle.fileNames.asSequence()
            .filter { it.endsWith(".litertlm", ignoreCase = true) }
            .mapNotNull { relative -> matchFile(File(root, relative)) }
            .take(2)
            .toList()
            .singleOrNull()
    }

    private fun matchFile(file: File): SpeechBundleMatch? {
        val candidates = variants.filter { it.sizeBytes == file.length() }
        if (candidates.isEmpty()) return null
        val hash =
            try {
                val header = ByteArray(HEADER_BYTES)
                DataInputStream(file.inputStream()).use { it.readFully(header) }
                Sha256Verifier.hashHex(header)
            } catch (_: IOException) {
                return null
            }
        val variant = candidates.singleOrNull { Sha256Verifier.matches(it.headerSha256, hash) }
        return variant?.let { SpeechBundleMatch(file.absolutePath, it) }
    }

    private companion object {
        // The header fingerprint identifies an export. Full-file hashes verify downloaded weights.
        const val HEADER_BYTES = 16 * 1024
    }
}

/** The engine and its pinned downloads disappear together when its provider module is removed. */
abstract class PackagedSpeechProvider(private val spec: PackagedSpeechSpec) : EngineProvider {
    final override val engineId get() = spec.id

    final override fun create(context: EngineContext) = PackagedSpeechEngine(context, spec)

    final override fun downloadableModels(): List<BuiltInModel> =
        spec.variants.filter { SpeechDelegate.CPU in it.delegates }.mapNotNull { variant ->
            variant.download?.let { pin ->
                BuiltInModel(
                    id = "${spec.id}-${pin.filename.substringBeforeLast('.')}",
                    displayName = spec.displayName(variant),
                    repoId = pin.repoId,
                    revision = pin.revision,
                    approxSizeMb = ((variant.sizeBytes + BYTES_PER_MB - 1) / BYTES_PER_MB).toInt(),
                    files = listOf(BuiltInFile(pin.filename, pin.filename, pin.sha256, variant.sizeBytes)),
                    requiresRuntimeId = SpeechTaskRuntime.MEDIAPIPE_ID,
                )
            }
        }

    private companion object {
        const val BYTES_PER_MB = 1_000_000L
    }
}

internal data class SpeechBundleMatch(
    val path: String,
    val variant: PackagedSpeechVariant,
)
