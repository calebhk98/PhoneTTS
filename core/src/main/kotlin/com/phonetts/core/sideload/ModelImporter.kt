package com.phonetts.core.sideload

import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelProblem
import com.phonetts.core.model.ModelResolutionException
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.resolver.Resolver
import java.io.File
import java.security.MessageDigest

/**
 * The auto-load entry point (spec §4 Phase 3, §6.2). Reads a user-picked location into a bundle,
 * resolves it to a descriptor (confident auto-detect that fails closed, else the user-pick
 * fallback the [Resolver] drives), and adds it to the [ModelCatalog] so it immediately appears
 * in the model list - no code change for a new model of a known family.
 *
 * This is the SAME pipeline the built-in models use (they are just resolved from a downloaded
 * manifest bundle instead of a sideloaded folder), which is exactly why auto-load is "almost
 * nothing new": inspect → resolve → register, triggered by a file drop.
 *
 * A bundle no engine can identify is a resolve failure, still surfaced to the caller (whoever
 * triggered the import - the launch-time re-scan, a Hugging Face download, a sideload) exactly as
 * before. But it is also recorded in the [catalog] as an [com.phonetts.core.registry.UnresolvedModel]
 * (issue #8) first, so the model isn't just invisible on disk - a "manage models" screen can list it
 * honestly as "downloaded, no engine available" rather than the app acting as if it were never
 * downloaded and misleadingly telling the user to redownload it.
 */
class ModelImporter(
    private val reader: BundleReader,
    private val resolver: Resolver,
    private val catalog: ModelCatalog,
    private val unavailableRuntime: (ModelDescriptor) -> String? = { null },
) {
    fun import(location: String): ModelDescriptor {
        val bundle = reader.read(location)
        return runCatching {
            if (bundle.hasPendingDownload) {
                throw ModelResolutionException(
                    ModelProblem.DOWNLOAD_INCOMPLETE,
                    "Resume the download from Browse to verify and finish it.",
                )
            }
            validate(resolver.resolve(bundle).withInstallation(bundle))
        }
            .onSuccess { catalog.add(it) }
            .onFailure { error ->
                val failure = error as? ModelResolutionException
                catalog.markUnresolved(
                    bundle.id,
                    failure?.explanation ?: error.message ?: "Could not identify this model",
                    failure?.problem ?: ModelProblem.UNRESOLVED,
                    bundle.source,
                )
            }
            .getOrThrow()
    }

    /**
     * Re-read [location] and resolve it via the engine the user manually chose ([engineId]),
     * rather than auto-detection - the actual, working end of the resolver's "fail closed, then
     * let the user pick" fallback (a downloaded-but-unresolved bundle previously only ever landed
     * as an [com.phonetts.core.registry.UnresolvedModel] with nothing that could act on it). On
     * success the bundle is added to the [catalog], which also drops its unresolved marker
     * ([com.phonetts.core.registry.ModelCatalog.add]). Any failure (unknown [engineId], or the
     * chosen engine's `forcedMatch` rejecting the bundle) propagates to the caller unchanged so a
     * "manage models" UI can show it rather than the app crashing.
     */
    fun importWithChosenEngine(
        location: String,
        engineId: String,
    ): ModelDescriptor {
        val bundle = reader.read(location)
        val descriptor = validate(resolver.resolveWithChosenEngine(bundle, engineId).withInstallation(bundle))
        catalog.add(descriptor)
        return descriptor
    }

    private fun validate(descriptor: ModelDescriptor): ModelDescriptor {
        val reason = unavailableRuntime(descriptor) ?: return descriptor
        throw ModelResolutionException(ModelProblem.RUNTIME_UNAVAILABLE, reason)
    }

    private fun ModelDescriptor.withInstallation(bundle: ModelBundle): ModelDescriptor {
        val root = bundle.rootPath?.let(::File)
        val fingerprint =
            root?.let { directory ->
                val digest = MessageDigest.getInstance("SHA-256")
                bundle.fileNames.sorted().forEach { name ->
                    val file = directory.resolve(name)
                    digest.update("${name.length}:$name:${file.length()}:${file.lastModified()}\n".encodeToByteArray())
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        return copy(source = source ?: bundle.source, installedAssetFingerprint = fingerprint)
    }
}
