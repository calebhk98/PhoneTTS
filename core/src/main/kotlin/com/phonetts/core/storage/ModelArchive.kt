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
        val folders = modelRoot.listFiles()?.filter { it.isDirectory }.orEmpty()
        val exportable = folders.mapNotNull { entriesOrNull(root, it) }
        require(exportable.isNotEmpty()) { "There are no complete models to back up." }
        require(exportable.sumOf { it.size } <= MAX_ENTRIES) { "Too many files for a model backup." }
        ZipOutputStream(destination).use { zip ->
            // Large model files are often already compressed or quantized. Avoid a second copy
            // or spending CPU compressing them before the provider receives the bytes.
            zip.setLevel(0)
            for (entries in exportable) {
                for (file in entries) {
                    checkActive()
                    zip.putNextEntry(ZipEntry(file.relativeTo(root).invariantSeparatorsPath))
                    file.inputStream().use { source ->
                        copyCheckingCancellation(source, zip, checkActive)
                    }
                    zip.closeEntry()
                }
            }
            zip.putNextEntry(ZipEntry(COMPLETE))
            zip.closeEntry()
        }
        return Export(exportable.size, folders.size - exportable.size)
    }

    fun extract(
        source: InputStream,
        stage: File,
        freeBytes: () -> Long,
        checkActive: () -> Unit = {},
    ): List<File> {
        require(stage.isDirectory && stage.list()?.isEmpty() == true)
        val models = linkedSetOf<File>()
        val names = hashSetOf<String>()
        ZipInputStream(source).use { zip ->
            while (true) {
                checkActive()
                val entry = zip.nextEntry ?: error("This model backup is incomplete or unsupported.")
                if (entry.name == COMPLETE) {
                    require(!entry.isDirectory && zip.read() == -1 && zip.nextEntry == null && models.isNotEmpty()) {
                        "Invalid model backup completion marker."
                    }
                    break
                }
                require(!entry.isDirectory && names.size < MAX_ENTRIES && names.add(entry.name)) {
                    "Duplicate, invalid, or excessive entries in the model backup."
                }
                val segments = pathSegments(entry.name)
                require(segments.size >= 2 && !entry.name.endsWith(DirectoryBundleReader.DOWNLOAD_SUFFIX)) {
                    "Unexpected file in model backup."
                }
                models += stage.resolve(segments.first())
                val output = stage.resolve(entry.name)
                require(output.parentFile.isDirectory || output.parentFile.mkdirs()) { "Couldn't stage the model folder." }
                output.outputStream().use {
                    CappedCopy.copy(cancellable(zip, checkActive), it, entry.size, output.name, freeBytes)
                }
                zip.closeEntry()
            }
        }
        return models.toList()
    }

    private fun entriesOrNull(root: File, model: File): List<File>? {
        val entries = model.walkTopDown().maxDepth(MAX_DEPTH + 1).onEnter { folder ->
            folder.canonicalFile == folder.absoluteFile
        }.onFail { _, error -> throw error }.filter { it != model }.toList()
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

    private fun copyCheckingCancellation(input: InputStream, output: OutputStream, checkActive: () -> Unit) =
        cancellable(input, checkActive).copyTo(output)

    private fun cancellable(input: InputStream, checkActive: () -> Unit) =
        object : InputStream() {
            override fun read(): Int {
                checkActive()
                return input.read()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                checkActive()
                return input.read(buffer, offset, length)
            }
        }
}
