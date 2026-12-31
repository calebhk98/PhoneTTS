package com.phonetts.core.sideload

import com.phonetts.core.model.ModelBundle
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelProblem
import com.phonetts.core.model.ModelResolutionException
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.resolver.Resolver
import java.io.File
import java.io.FileNotFoundException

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
    private val content: InstalledContent = InstalledContent(),
    private val unavailableRuntime: (ModelDescriptor) -> String? = { null },
) {
    fun import(
        location: String,
        verify: Boolean = true,
    ): ModelDescriptor {
        val bundle = reader.read(location)
        val previous = catalog.get(bundle.id)?.takeIf { verify && it.installationRoot == bundle.rootPath }
        return runCatching {
            if (bundle.hasPendingDownload) {
                throw ModelResolutionException(
                    ModelProblem.DOWNLOAD_INCOMPLETE,
                    "Resume the download from Browse to verify and finish it.",
                )
            }
            validate(resolver.resolve(bundle)).withInstallation(bundle, verify)
        }
            .onSuccess { catalog.add(it) }
            .onFailure { error ->
                val failure = error as? ModelResolutionException
                catalog.markUnresolved(
                    bundle.id,
                    failure?.explanation ?: error.message ?: "Could not identify this model",
                    failure?.problem ?: ModelProblem.UNRESOLVED,
                    bundle.source,
                    replacing = previous,
                    manualImport = bundle.manualImport,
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
        val descriptor =
            validate(resolver.resolveWithChosenEngine(bundle, engineId))
                .withInstallation(bundle, verify = true)
        catalog.add(descriptor)
        return descriptor
    }

    private fun validate(descriptor: ModelDescriptor): ModelDescriptor {
        val reason = unavailableRuntime(descriptor) ?: return descriptor
        throw ModelResolutionException(ModelProblem.RUNTIME_UNAVAILABLE, reason)
    }

    fun verify(
        descriptor: ModelDescriptor,
        checkActive: () -> Unit,
    ): ModelDescriptor {
        val root = descriptor.installationRoot ?: return descriptor
        if (!File(root).isDirectory || descriptor.assetPaths.values.any { !File(it).exists() }) {
            throw FileNotFoundException("The model installation or a required asset is missing")
        }
        val bundle = reader.read(root)
        if (bundle.hasPendingDownload) {
            throw ModelResolutionException(ModelProblem.DOWNLOAD_INCOMPLETE, "The model download is incomplete")
        }
        val fingerprint = content.fingerprint(bundle, verify = true, checkActive)
        val updated = descriptor.copy(installedAssetFingerprint = fingerprint)
        catalog.replaceIfCurrent(descriptor, updated)
        return updated
    }

    private fun ModelDescriptor.withInstallation(
        bundle: ModelBundle,
        verify: Boolean,
    ): ModelDescriptor =
        copy(
            source = source ?: bundle.source,
            manualImport = bundle.manualImport,
            installationRoot = bundle.rootPath,
            installedAssetFingerprint = content.fingerprint(bundle, verify),
        )
}
