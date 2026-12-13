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
    private const val PROGRESS_INTERVAL_NANOS = 200_000_000L

    data class Export(val modelCount: Int, val skipped: Int)

    data class Progress(
        val filesCompleted: Int = 0,
        val totalFiles: Int? = null,
        val bytesTransferred: Long = 0,
        val totalBytes: Long? = null,
        val currentFile: String? = null,
    )

    private class Transfer(
        initial: Progress,
        private val report: (Progress) -> Unit,
    ) {
        private var progress = initial
        private var lastReport = System.nanoTime()
        private var bytesTransferred = initial.bytesTransferred

        init {
            report(progress)
        }

        fun start(name: String) = publish(progress.copy(currentFile = name))

        fun complete() = publish(progress.copy(filesCompleted = progress.filesCompleted + 1, currentFile = null))

        fun add(bytes: Int) {
            bytesTransferred += bytes
            if (System.nanoTime() - lastReport >= PROGRESS_INTERVAL_NANOS) publish(progress)
        }

        private fun publish(next: Progress) {
            progress = next.copy(bytesTransferred = bytesTransferred)
            lastReport = System.nanoTime()
            report(progress)
        }
    }

    fun write(
        modelRoot: File,
        destination: OutputStream,
        onProgress: (Progress) -> Unit = {},
        beforeCompletion: () -> Unit = {},
        checkActive: () -> Unit = {},
    ): Export {
        checkActive()
        val root = modelRoot.canonicalFile
        val folders = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val exportable = folders.mapNotNull { entriesOrNull(root, it, checkActive) }
        require(exportable.isNotEmpty()) { "There are no complete models to back up." }
        require(exportable.sumOf { it.size } <= MAX_ENTRIES) { "Too many files for a model backup." }
        val files = exportable.flatten().map { ExportFile(it, it.length(), it.lastModified()) }
        val transfer = Transfer(Progress(totalFiles = files.size, totalBytes = files.sumOf { it.size }), onProgress)
        ZipOutputStream(destination).use { zip ->
            // Large model files are often already compressed or quantized. Avoid a second copy
            // or spending CPU compressing them before the provider receives the bytes.
            zip.setLevel(0)
            files.forEach { file ->
                file.requireUnchanged()
                transfer.start(file.path.name)
                writeFile(zip, root, file.path, checkActive, transfer::add)
                file.requireUnchanged()
                transfer.complete()
            }
            checkActive()
            files.forEach(ExportFile::requireUnchanged)
            beforeCompletion()
            zip.putNextEntry(ZipEntry(COMPLETE))
            zip.closeEntry()
        }
        return Export(exportable.size, folders.size - exportable.size)
    }

    private data class ExportFile(
        val path: File,
        val size: Long,
        val modifiedAt: Long,
    ) {
        fun requireUnchanged() {
            check(path.isFile && path.length() == size && path.lastModified() == modifiedAt) {
                "${path.name} changed during backup. Wait for model file operations to finish, then try again."
            }
        }
    }

    private fun writeFile(
        zip: ZipOutputStream,
        root: File,
        file: File,
        checkActive: () -> Unit,
        onBytes: (Int) -> Unit,
    ) {
        checkActive()
        zip.putNextEntry(ZipEntry(file.relativeTo(root).invariantSeparatorsPath))
        file.inputStream().use { source -> cancellable(source, checkActive).copyTo(counting(zip, onBytes)) }
        zip.closeEntry()
    }

    fun extract(
        source: InputStream,
        stage: File,
        freeBytes: () -> Long,
        onProgress: (Progress) -> Unit = {},
        checkActive: () -> Unit = {},
    ): List<File> {
        require(stage.isDirectory && stage.list()?.isEmpty() == true)
        val transfer = Transfer(Progress(), onProgress)
        return ZipInputStream(source).use { zip ->
            readBackup(zip, stage, freeBytes, checkActive, transfer)
        }
    }

    private fun readBackup(
        zip: ZipInputStream,
        stage: File,
        freeBytes: () -> Long,
        checkActive: () -> Unit,
        transfer: Transfer,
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
            transfer.start(entry.name.substringAfterLast('/'))
            models += extractFile(zip, entry, stage, freeBytes, checkActive, transfer::add)
            transfer.complete()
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
        onBytes: (Int) -> Unit,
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
            CappedCopy.copy(cancellable(zip, checkActive), counting(it, onBytes), entry.size, output.name, freeBytes)
        }
        zip.closeEntry()
        return stage.resolve(segments.first())
    }

    private fun entriesOrNull(
        root: File,
        model: File,
        checkActive: () -> Unit,
    ): List<File>? {
        val entries =
            model.walkTopDown().onEnter { folder ->
                require(folder.canonicalFile == folder.absoluteFile) { "A model contains a filesystem link." }
                if (folder != model) pathSegments(folder.relativeTo(root).invariantSeparatorsPath)
                true
            }.onFail { _, error -> throw error }.filter {
                checkActive()
                it != model
            }.take(MAX_ENTRIES + 1).toList()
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

    private fun counting(
        output: OutputStream,
        onBytes: (Int) -> Unit,
    ) = object : OutputStream() {
        override fun write(value: Int) {
            output.write(value)
            onBytes(1)
        }

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            output.write(buffer, offset, length)
            onBytes(length)
        }
    }
}
