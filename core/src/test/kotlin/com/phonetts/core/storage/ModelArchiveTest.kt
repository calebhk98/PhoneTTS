package com.phonetts.core.storage

import com.phonetts.core.sideload.DirectoryBundleReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ModelArchiveTest {
    @Test
    fun roundTripPreservesFoldersAndSkipsInterruptedDownloads() =
        withStorage { root, stage ->
            root.resolve("model/runtime").mkdirs()
            root.resolve("model/model.onnx").writeText("weights")
            root.resolve("model/runtime/config.json").writeText("{}")
            root.resolve("incomplete").mkdir()
            root.resolve("incomplete/model.onnx${DirectoryBundleReader.DOWNLOAD_SUFFIX}").writeText("partial")
            val bytes = ByteArrayOutputStream()

            val export = ModelArchive.write(root, bytes)
            val restored = ModelArchive.extract(bytes.toByteArray().inputStream(), stage, { AMPLE_BYTES })

            assertEquals(ModelArchive.Export(1, 1), export)
            assertEquals(listOf("model"), restored.map { it.name })
            assertEquals("weights", stage.resolve("model/model.onnx").readText())
            assertEquals("{}", stage.resolve("model/runtime/config.json").readText())
        }

    @Test
    fun reportsExportTotalsAndStreamingRestoreWithoutInventingTotals() =
        withStorage { root, stage ->
            val model = root.resolve("model").apply { mkdir() }
            model.resolve("weights").writeBytes(ByteArray(30_000))
            model.resolve("config").writeText("{}")
            val export = mutableListOf<ModelArchive.Progress>()
            val restore = mutableListOf<ModelArchive.Progress>()
            val bytes = ByteArrayOutputStream()
            ModelArchive.write(root, bytes, onProgress = export::add)
            ModelArchive.extract(bytes.toByteArray().inputStream(), stage, { AMPLE_BYTES }, onProgress = restore::add)
            assertEquals(ModelArchive.Progress(totalFiles = 2, totalBytes = 30_002), export.first())
            assertEquals(ModelArchive.Progress(2, 2, 30_002, 30_002), export.last())
            assertEquals(ModelArchive.Progress(), restore.first())
            assertEquals(ModelArchive.Progress(filesCompleted = 2, bytesTransferred = 30_002), restore.last())
        }

    @Test
    fun cancelledExportCannotBeRestoredAsACompleteArchive() =
        withStorage { root, stage ->
            root.resolve("model").apply { mkdir() }.resolve("weights").writeBytes(ByteArray(30_000))
            val bytes = ByteArrayOutputStream()
            var copying = false
            var activeChecks = 0
            assertFailsWith<CancellationException> {
                ModelArchive.write(root, bytes, onProgress = { copying = it.currentFile != null }) {
                    if (copying && ++activeChecks > 2) throw CancellationException()
                }
            }
            assertFailsWith<IllegalStateException> {
                ModelArchive.extract(bytes.toByteArray().inputStream(), stage, { AMPLE_BYTES })
            }
            assertEquals(30_000L, root.resolve("model/weights").length())
        }

    @Test
    fun rejectsPathsOutsideTheStagingDirectory() =
        withStorage { _, stage ->
            for (name in listOf("../outside", "model/../outside", "model\\outside", "model/./same")) {
                assertFailsWith<IllegalArgumentException> {
                    ModelArchive.extract(
                        archive(name),
                        stage,
                        { AMPLE_BYTES },
                    )
                }
            }
            assertFalse(stage.parentFile.resolve("outside").exists())
        }

    @Test
    fun refusesBackupsWithoutCompletionMarker() =
        withStorage { _, stage ->
            assertFailsWith<IllegalStateException> {
                ModelArchive.extract(archive("model/weights"), stage, { AMPLE_BYTES })
            }
        }

    @Test
    fun enforcesStorageBudgetDuringExtraction() =
        withStorage { _, stage ->
            assertFailsWith<IOException> {
                ModelArchive.extract(archive("model/weights"), stage, { 0L })
            }
        }

    private fun withStorage(block: (File, File) -> Unit) {
        val temp = createTempDirectory().toFile()
        try {
            block(temp.resolve("models").apply { mkdir() }, temp.resolve("stage").apply { mkdir() })
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun archive(entry: String): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry(entry))
            zip.write(byteArrayOf(1))
            zip.closeEntry()
        }
        return bytes.toByteArray().inputStream()
    }

    private companion object {
        const val AMPLE_BYTES = 1_000_000_000L
    }
}
