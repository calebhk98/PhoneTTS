package com.phonetts.core.metrics

import com.phonetts.core.model.ModelDescriptor
import java.security.MessageDigest

/**
 * A standardized benchmark series uses the installed model ID and exact test configuration.
 * A new graph revision, variant, speaker or benchmark protocol starts a separate series.
 */
object ModelBenchmark {
    private const val PREFIX = "model-benchmark-v1:"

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
        val fingerprint = fields.joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(fingerprint.encodeToByteArray())
        return PREFIX + hash.joinToString("") { "%02x".format(it) }
    }

    fun isModelSeries(key: String): Boolean = key.startsWith(PREFIX)
}
