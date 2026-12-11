package com.phonetts.app

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Where downloaded/sideloaded model folders live on device, and how their names are made
 * filesystem-safe. Shared by the sideload and Hugging Face download paths so the app-private
 * layout is defined in exactly one place (spec §8: weights live in app-private storage).
 */
object ModelStorage {
    const val MODELS_DIR = "models"
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")

    fun sanitize(name: String): String =
        name.replace(UNSAFE_CHARS, "_").takeUnless { it.isBlank() || it == "." || it == ".." } ?: "model"

    private val installLock = Any()

    /** The app-private directory a model with [name] is stored under, within [filesDir]. */
    fun modelDir(filesDir: File, name: String): File = File(filesDir, "$MODELS_DIR/${sanitize(name)}")

    /** Reserves a download destination under the same lock used to publish staged imports. */
    fun prepareDownload(filesDir: File, name: String): File = synchronized(installLock) {
        modelDir(filesDir, name).also { check(it.isDirectory || it.mkdirs()) { "Model storage is unavailable." } }
    }

    internal fun <T> inStagingDirectory(base: File, work: (File) -> T): T {
        val stage = base.resolve(".phonetts-import-${UUID.randomUUID()}")
        check(stage.mkdirs()) { "Couldn't stage files in model storage." }
        return try {
            work(stage)
        } finally {
            stage.deleteRecursively()
        }
    }

    /** Publish whole folders with a same-volume rename. Existing local models take precedence. */
    internal fun installBundles(base: File, bundles: List<File>): Int = synchronized(installLock) {
        val models = base.resolve(MODELS_DIR)
        check(models.isDirectory || models.mkdirs()) { "Model storage is unavailable." }
        val newlyInstalled = mutableListOf<Pair<File, File>>()
        try {
            for (staged in bundles) {
                val target = models.resolve(staged.name)
                if (target.exists()) continue
                if (!staged.renameTo(target)) throw IOException("Couldn't install model folder ${staged.name}.")
                newlyInstalled += target to staged
            }
        } catch (failure: IOException) {
            for ((target, staged) in newlyInstalled.asReversed()) {
                if (!target.renameTo(staged)) failure.addSuppressed(IOException("Couldn't roll back ${target.name}."))
            }
            throw failure
        }
        newlyInstalled.size
    }

    /**
     * Total size in bytes of every file under the model directory for [name], or 0 if that
     * directory doesn't exist. Used to show per-model storage usage (spec §1.1.6 "removable
     * models" - you can't judge whether removal is worth it without seeing what it costs).
     *
     * Bug #7: [File.listFiles] (what [File.walkTopDown] uses internally) can return `null` - a
     * silent readdir() failure treated as "empty directory" rather than an error - for a
     * directory that [File.isDirectory] (a plain stat()) already confirmed exists. This is a real,
     * documented quirk on scoped/removable storage (an SD card via the relocated storage location,
     * spec issue #4/#5) and on some OEM builds, exactly the budget/SD-card hardware this app
     * targets. That silent-empty result is indistinguishable from a genuinely empty folder, so a
     * fully-downloaded model can report 0 B. [sizeOfTree] recurses by hand and falls back to
     * `java.nio.file` - a different syscall path (`Files.newDirectoryStream`) - whenever the
     * classic `File` listing comes back empty for a directory that demonstrably has content on
     * disk that stat() can already see is there.
     */
    fun sizeBytes(filesDir: File, name: String): Long {
        val dir = modelDir(filesDir, name)
        if (!dir.isDirectory) return 0L
        return sizeOfTree(dir)
    }

    // `File.listFiles()` returning `null` (as opposed to a non-null EMPTY array, which just means
    // "genuinely no entries") is a hard readdir() failure signal, distinct from "empty" - but
    // walkTopDown() silently treats both the same way, as zero. Recurse by hand so a subtree that
    // fails this way is retried via NIO (a different syscall path, `Files.newDirectoryStream` /
    // `Files.walk`) instead of the whole model silently pricing out at 0 B.
    private fun sizeOfTree(dir: File): Long {
        val children = dir.listFiles() ?: return NioFallback.sizeBytesIfAvailable(dir)
        return children.sumOf { child -> if (child.isDirectory) sizeOfTree(child) else child.length() }
    }

    // Isolated in its own object (not inlined into sizeOfTree) so a pre-API-26 runtime - minSdk is
    // 24, and java.nio.file only exists natively from API 26 with no desugaring configured for this
    // module - never has to resolve java.nio.file.* while verifying ModelStorage itself; only
    // touching this object (guarded below) forces that resolution, and only on API 26+.
    private object NioFallback {
        fun sizeBytesIfAvailable(dir: File): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return 0L
            return runCatching { walk(dir) }.getOrDefault(0L)
        }

        @RequiresApi(Build.VERSION_CODES.O)
        private fun walk(dir: File): Long {
            val path = dir.toPath()
            return java.nio.file.Files.walk(path).use { stream ->
                var total = 0L
                stream.forEach { p -> if (java.nio.file.Files.isRegularFile(p)) total += java.nio.file.Files.size(p) }
                total
            }
        }
    }

    /**
     * Recursively deletes the model directory for [name]. Returns true if it existed and was
     * removed, false if there was nothing there to delete.
     */
    fun delete(filesDir: File, name: String): Boolean {
        val dir = modelDir(filesDir, name)
        if (!dir.exists()) return false
        return dir.deleteRecursively()
    }
}
