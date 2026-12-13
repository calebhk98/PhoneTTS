package com.phonetts.app.sideload

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.phonetts.app.ModelStorage
import com.phonetts.core.storage.ModelArchive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.io.File
import kotlin.coroutines.coroutineContext

class ModelBackupControl(private val onFinalizing: () -> Unit) {
    private enum class Phase { TRANSFERRING, STOPPING, FINALIZING }
    private var phase = Phase.TRANSFERRING

    @Synchronized
    fun requestCancel(): Boolean {
        if (phase != Phase.TRANSFERRING) return false
        phase = Phase.STOPPING
        return true
    }

    @Synchronized
    fun checkActive() {
        if (phase == Phase.STOPPING) throw CancellationException("Model transfer cancelled")
    }

    @Synchronized
    fun finalizeTransfer() {
        checkActive()
        phase = Phase.FINALIZING
        onFinalizing()
    }
}

internal class ModelBackup(
    private val context: Context,
    private val baseDir: () -> File,
    private val reloadCatalog: () -> Unit,
) {
    suspend fun export(uri: Uri, control: ModelBackupControl, onProgress: (ModelArchive.Progress) -> Unit): String {
        val scope = coroutineContext
        control.checkActive()
        val models = baseDir().resolve(ModelStorage.MODELS_DIR)
        val destination = context.contentResolver.openOutputStream(uri, "wt") ?: error("Couldn't open the backup destination.")
        val result = destination.use { ModelArchive.write(models, it, onProgress, beforeCompletion = control::finalizeTransfer) {
            scope.ensureActive()
            control.checkActive()
        } }
        val skipped = if (result.skipped > 0) " Skipped ${result.skipped} incomplete model folders." else ""
        return "Backed up ${result.modelCount} model folders.$skipped"
    }

    suspend fun restore(uri: Uri, control: ModelBackupControl, onProgress: (ModelArchive.Progress) -> Unit): String {
        val scope = coroutineContext
        control.checkActive()
        val base = baseDir()
        val input = context.contentResolver.openInputStream(uri) ?: error("Couldn't open the backup.")
        return input.use { source ->
            ModelStorage.inStagingDirectory(base) { stage ->
                val bundles = ModelArchive.extract(source, stage, { StatFs(base.path).availableBytes }, onProgress) {
                    scope.ensureActive()
                    control.checkActive()
                }
                scope.ensureActive()
                check(base == baseDir()) { "Model storage changed during the restore. Select the backup again." }
                control.finalizeTransfer()
                val restored = ModelStorage.installBundles(base, bundles)
                if (restored > 0) reloadCatalog()
                "Restored $restored model folders. Kept ${bundles.size - restored} existing folders."
            }
        }
    }
}
