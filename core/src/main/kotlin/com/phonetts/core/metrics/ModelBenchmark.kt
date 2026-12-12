package com.phonetts.core.metrics

import com.phonetts.core.model.ModelDescriptor
import java.security.MessageDigest

/**
 * A standardized benchmark series uses the installed model ID and exact test configuration.
 * A new graph revision, variant, speaker or benchmark protocol starts a separate series.
 */
object ModelBenchmark {
    private const val ORIGINAL_PREFIX = "model-benchmark-v1:"
    private const val ASSET_PREFIX = "model-benchmark-v2:"

    fun key(model: ModelDescriptor): String {
        val fields =
            listOf(
                model.modelId,
                model.engineId,
                model.source?.repoId.orEmpty(),
                model.source?.revision.orEmpty(),
                model.source?.variant.orEmpty(),
                model.defaultVoiceId,
                model.sampleRate.toString(),
            ) + model.parameters.sortedBy { it.id }.flatMap { listOf(it.id, it.default.toString()) } +
                model.assetPaths.toSortedMap().flatMap { (name, path) -> listOf(name, path.substringAfterLast('/')) }
        val scopedFields = fields + listOfNotNull(model.installedAssetFingerprint)
        val fingerprint = scopedFields.joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(fingerprint.encodeToByteArray())
        val prefix = if (model.installedAssetFingerprint == null) ORIGINAL_PREFIX else ASSET_PREFIX
        return prefix + hash.joinToString("") { "%02x".format(it) }
    }

    fun isModelSeries(key: String): Boolean = key.startsWith(ORIGINAL_PREFIX) || key.startsWith(ASSET_PREFIX)
}
