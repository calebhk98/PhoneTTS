package com.phonetts.app.sideload

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.documentfile.provider.DocumentFile
import com.phonetts.app.ModelStorage
import com.phonetts.core.download.CappedCopy
import com.phonetts.core.download.SafePath
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.sideload.ModelImporter
import com.phonetts.core.sideload.DirectoryBundleReader
import java.io.File

/**
 * Android glue for "download a model, then select it and use it" (spec §4 Phase 3).
 *
 * The user picks a folder - e.g. an unzipped Hugging Face model sitting in Downloads - with the
 * Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`). We copy it into app-private storage
 * (spec §8: weights live in app-private storage, never bundled) and hand that plain filesystem
 * path to the tested core [ModelImporter], which reads it with `DirectoryBundleReader`, resolves
 * it (auto-detect that fails closed, else the user-pick fallback), and catalogs it.
 *
 * NO model-specific code lives here: detection and descriptor building are entirely the core
 * resolver's job, so a new model of a known family works with ZERO changes to this class.
 *
 * Shares [CappedCopy] (built on [com.phonetts.core.download.DownloadStorageCap]) with
 * [com.phonetts.app.hf.HfDownloader] so every ingestion path (a Hugging Face download AND a
 * sideloaded folder picked via the file picker) is guarded by the identical free-space rule - a
 * user importing a huge folder can no longer silently fill the device the way an unguarded
 * `copyTo` previously allowed.
 *
 * NOTE: this is the platform half of Phase 3 and requires the Android SDK to compile/run - it
 * is exercised on-device, not by the JVM seam tests. The logic it delegates to (reader → resolve
 * → catalog) is fully covered by :core and :integration tests.
 */
class SideloadCoordinator(
    private val context: Context,
    private val importer: ModelImporter,
    // Read fresh each import (not cached) so a folder is copied under the CURRENT model-storage base
    // even after the user relocates storage to an SD card (issues #4/#5) - the same base the
    // downloader writes to and Manage sizes/deletes/scans, so a sideloaded model never lands in a
    // stale internal dir where it would size as 0 B and be invisible to the catalog scan.
    private val modelsBaseDir: () -> File,
    // Injectable so the guard stays deterministic in tests, exactly like HfDownloader's own
    // freeBytes hook. Reads the CURRENT base dir's filesystem (not a fixed one) for the same
    // SD-card-relocation reason as [modelsBaseDir] above.
    private val freeBytes: () -> Long = { StatFs(modelsBaseDir().apply { mkdirs() }.path).availableBytes },
) {
    data class ImportProgress(
        val filesCompleted: Int,
        val totalFiles: Int?,
        val bytesCopied: Long,
        val currentFile: String? = null,
        val inspecting: Boolean = false,
    )

    private class CopyProgress(private val totalFiles: Int?, private val report: (ImportProgress) -> Unit) {
        private var files = 0
        private var bytes = 0L

        fun start(name: String) = report(ImportProgress(files, totalFiles, bytes, name))

        fun finish(count: Long) {
            files++
            bytes += count
            report(ImportProgress(files, totalFiles, bytes))
        }

        fun inspect() = report(ImportProgress(files, totalFiles, bytes, inspecting = true))
    }

    /** Copy the user-picked folder into app-managed storage and import it into the catalog. */
    fun importFromTree(treeUri: Uri, onProgress: (ImportProgress) -> Unit = {}): ModelDescriptor {
        val picked = DocumentFile.fromTreeUri(context, treeUri) ?: error("Couldn't open the selected folder.")
        require(picked.isDirectory && picked.canRead()) { "The selected folder is unavailable or access was revoked." }
        val progress = CopyProgress(null, onProgress)
        return install(picked.name ?: "model", progress) { destination ->
            copyTree(picked, destination, 0, intArrayOf(MAX_FILES), progress)
        }
    }

    fun importFromFiles(uris: List<Uri>, onProgress: (ImportProgress) -> Unit = {}): ModelDescriptor {
        require(uris.isNotEmpty() && uris.size <= MAX_FILES) { "Select the model and its companion files." }
        val files = uris.map { uri ->
            DocumentFile.fromSingleUri(context, uri) ?: error("Couldn't open a selected file.")
        }
        val firstFileName = files.first().name ?: "model"
        val progress = CopyProgress(files.size, onProgress)
        return install(firstFileName.substringBeforeLast('.'), progress) { destination ->
            for (file in files) {
                val name = checkName(file.name)
                require(file.isFile && file.canRead()) { "A selected file is unavailable or access was revoked." }
                progress.start(name)
                progress.finish(copyFile(file.uri, destination.resolve(name), file.length()))
            }
        }
    }

    private fun install(name: String, progress: CopyProgress, copy: (File) -> Unit): ModelDescriptor {
        val base = modelsBaseDir()
        val target = ModelStorage.modelDir(base, name)
        check(!target.exists()) { "A model folder with this name is already installed. Rename the source or remove the existing model first." }
        ModelStorage.inStagingDirectory(base) { stage ->
            val bundle = stage.resolve(target.name)
            check(bundle.mkdir()) { "Couldn't prepare the model folder." }
            copy(bundle)
            check(bundle.walkTopDown().any { it.isFile }) { "The selection contains no model files." }
            bundle.resolve(DirectoryBundleReader.MANUAL_IMPORT_MARKER).writeText("1")
            check(base == modelsBaseDir()) { "Model storage changed during import. Select the source again." }
            check(ModelStorage.installBundles(base, listOf(bundle)) == 1) { "A model folder with this name is already installed." }
        }
        progress.inspect()
        return importer.import(target.absolutePath)
    }

    // The same bounded recursive copy is used for tests and for real DocumentsProvider trees.
    internal fun copyTree(source: DocumentFile, destination: File) {
        copyTree(source, destination, 0, intArrayOf(MAX_FILES), CopyProgress(null) {})
    }

    private fun copyTree(source: DocumentFile, destination: File, depth: Int, remaining: IntArray, progress: CopyProgress) {
        require(depth <= MAX_DEPTH) { "The selected folder is nested too deeply." }
        check(destination.isDirectory || destination.mkdirs()) { "Couldn't create a model folder." }
        for (child in source.listFiles()) {
            require(remaining[0]-- > 0) { "The selected folder contains too many entries." }
            val name = checkName(child.name)
            if (child.isDirectory) {
                copyTree(child, destination.resolve(name), depth + 1, remaining, progress)
                continue
            }
            require(child.isFile) { "The selected folder contains an unavailable file." }
            progress.start(name)
            progress.finish(copyFile(child.uri, destination.resolve(name), child.length()))
        }
    }

    private fun checkName(name: String?): String {
        require(name != null && SafePath.isSafe(name) && name != "." && '/' !in name && '\\' !in name && '\u0000' !in name) {
            "The selected files contain an invalid name."
        }
        return name
    }

    // Same free-space guard HfDownloader applies to a network download (spec: never let ingestion
    // fill the device to 0 bytes), via the shared [CappedCopy] helper - upfront against the
    // SAF-reported [advertisedLength] (skipped when that's <= 0 - some providers don't report a
    // size, same "unknown size" case the download path's upfront check already tolerates), AND
    // while streaming, since a provider's advertised length is not a guarantee of the real byte
    // count.
    private fun copyFile(
        source: Uri,
        target: File,
        advertisedLength: Long,
    ): Long {
        require(!target.exists()) { "The selection contains more than one file named ${target.name}." }
        val input = context.contentResolver.openInputStream(source) ?: error("Couldn't read a selected model file.")
        return input.use { stream ->
            target.outputStream().use { out ->
                CappedCopy.copy(stream, out, advertisedLength, target.name, freeBytes)
            }
        }
    }
    private companion object {
        const val MAX_DEPTH = 12
        const val MAX_FILES = 20_000
    }
}
