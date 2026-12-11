package com.phonetts.core.storage

import com.phonetts.core.download.CappedCopy
import com.phonetts.core.download.SafePath
import com.phonetts.core.sideload.DirectoryBundleReader
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A portable ZIP of complete model directories. Paths and source metadata retain their names so
 * the existing catalog can rediscover a restored model. Extraction happens in a disposable staging
 * directory before any model is installed. The final marker detects interrupted streaming exports.
 */
object ModelArchive {
    private const val COMPLETE = "phonetts-model-backup-v1.complete"
    private const val MAX_ENTRIES = 20_000
    private const val MAX_DEPTH = 12

    data class Export(val modelCount: Int, val skipped: Int)

    fun write(
        modelRoot: File,
        destination: OutputStream,
        checkActive: () -> Unit = {},
    ): Export {
        val root = modelRoot.canonicalFile
        val folders = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val exportable = folders.mapNotNull { entriesOrNull(root, it) }
        require(exportable.isNotEmpty()) { "There are no complete models to back up." }
        require(exportable.sumOf { it.size } <= MAX_ENTRIES) { "Too many files for a model backup." }
        ZipOutputStream(destination).use { zip ->
            // Large model files are often already compressed or quantized. Avoid a second copy
            // or spending CPU compressing them before the provider receives the bytes.
            zip.setLevel(0)
            exportable.flatten().forEach { file -> writeFile(zip, root, file, checkActive) }
            zip.putNextEntry(ZipEntry(COMPLETE))
            zip.closeEntry()
        }
        return Export(exportable.size, folders.size - exportable.size)
    }

    private fun writeFile(
        zip: ZipOutputStream,
        root: File,
        file: File,
        checkActive: () -> Unit,
    ) {
        checkActive()
        zip.putNextEntry(ZipEntry(file.relativeTo(root).invariantSeparatorsPath))
        file.inputStream().use { source -> cancellable(source, checkActive).copyTo(zip) }
        zip.closeEntry()
    }

    fun extract(
        source: InputStream,
        stage: File,
        freeBytes: () -> Long,
        checkActive: () -> Unit = {},
    ): List<File> {
        require(stage.isDirectory && stage.list()?.isEmpty() == true)
        return ZipInputStream(source).use { zip -> readBackup(zip, stage, freeBytes, checkActive) }
    }

    private fun readBackup(
        zip: ZipInputStream,
        stage: File,
        freeBytes: () -> Long,
        checkActive: () -> Unit,
    ): List<File> {
        val models = linkedSetOf<File>()
        var count = 0
        while (true) {
            checkActive()
            val entry = zip.nextEntry ?: error("This model backup is incomplete or unsupported.")
            if (entry.name == COMPLETE) {
                checkCompletion(zip, entry, models.isNotEmpty())
                return models.toList()
            }
            require(++count <= MAX_ENTRIES) { "Too many entries in the model backup." }
            models += extractFile(zip, entry, stage, freeBytes, checkActive)
        }
    }

    private fun checkCompletion(
        zip: ZipInputStream,
        entry: ZipEntry,
        hasModels: Boolean,
    ) {
        require(!entry.isDirectory && hasModels && zip.read() == -1 && zip.nextEntry == null) {
            "Invalid model backup completion marker."
        }
    }

    private fun extractFile(
        zip: ZipInputStream,
        entry: ZipEntry,
        stage: File,
        freeBytes: () -> Long,
        checkActive: () -> Unit,
    ): File {
        val segments = pathSegments(entry.name)
        val incomplete = entry.name.endsWith(DirectoryBundleReader.DOWNLOAD_SUFFIX)
        require(!entry.isDirectory && segments.size >= 2 && !incomplete) {
            "Unexpected file in model backup."
        }
        val output = stage.resolve(entry.name)
        require(!output.exists()) { "Duplicate file in the model backup." }
        val parent = output.parentFile
        require(parent.isDirectory || parent.mkdirs()) { "Couldn't stage the model folder." }
        output.outputStream().use {
            CappedCopy.copy(cancellable(zip, checkActive), it, entry.size, output.name, freeBytes)
        }
        zip.closeEntry()
        return stage.resolve(segments.first())
    }

    private fun entriesOrNull(
        root: File,
        model: File,
    ): List<File>? {
        val entries =
            model.walkTopDown().onEnter { folder ->
                require(folder.canonicalFile == folder.absoluteFile) { "A model contains a filesystem link." }
                if (folder != model) pathSegments(folder.relativeTo(root).invariantSeparatorsPath)
                true
            }.onFail { _, error -> throw error }.filter { it != model }.take(MAX_ENTRIES + 1).toList()
        require(entries.size <= MAX_ENTRIES) { "Too many entries in the model folder." }
        if (entries.isEmpty() || entries.any { it.name.endsWith(DirectoryBundleReader.DOWNLOAD_SUFFIX) }) return null
        return entries.filter { it.isFile }.onEach { file ->
            require(file.canonicalFile == file.absoluteFile) { "A model contains a filesystem link." }
            pathSegments(file.relativeTo(root).invariantSeparatorsPath)
        }.takeIf { it.isNotEmpty() }
    }

    private fun pathSegments(name: String): List<String> {
        require(SafePath.isSafe(name) && '\\' !in name && '\u0000' !in name) { "Invalid path in model backup." }
        val segments = name.split('/')
        require(segments.size <= MAX_DEPTH && segments.none { it == "." }) { "Invalid model folder structure." }
        return segments
    }

    private fun cancellable(
        input: InputStream,
        checkActive: () -> Unit,
    ) = object : InputStream() {
        override fun read(): Int {
            checkActive()
            return input.read()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            checkActive()
            return input.read(buffer, offset, length)
        }
    }
}
