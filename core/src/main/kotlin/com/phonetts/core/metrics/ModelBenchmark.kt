package com.phonetts.core.metrics

import com.phonetts.core.model.ModelDescriptor
import java.security.MessageDigest

/** Identity excludes presentation names and includes the tested speaker, settings and protocol. */
object ModelBenchmark {
    private const val CURRENT_PREFIX = "model-benchmark-v3:"

    fun key(model: ModelDescriptor): String {
        val profile = BenchmarkProfile.forModel(model)
        val fields =
            listOf(
                installationKey(model), model.defaultVoiceId, model.sampleRate.toString(),
                profile.id, profile.selectedLanguage.orEmpty(),
            ) +
                model.parameters.sortedBy { it.id }.flatMap {
                    listOf(it.id, it.default.toString()) + it.choices
                }
        return CURRENT_PREFIX + digest(fields)
    }

    fun installationKey(model: ModelDescriptor): String =
        digest(
            listOf(
                model.modelId, model.engineId, model.source?.repoId.orEmpty(),
                model.source?.revision.orEmpty(), model.source?.variant.orEmpty(),
                model.installedAssetFingerprint.orEmpty(),
            ) + model.assetPaths.toSortedMap().flatMap { (name, path) -> listOf(name, path.substringAfterLast('/')) },
        )

    fun isModelSeries(key: String): Boolean =
        key.startsWith(CURRENT_PREFIX) ||
            key.startsWith("model-benchmark-v1:") || key.startsWith("model-benchmark-v2:")

    internal fun digest(fields: List<String>): String {
        val encoded = fields.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(encoded.encodeToByteArray()).digestHex()
    }
}

internal fun ByteArray.digestHex(): String = joinToString("") { "%02x".format(it) }
