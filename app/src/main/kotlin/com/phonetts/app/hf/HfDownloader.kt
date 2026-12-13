package com.phonetts.app.hf

import android.os.StatFs
import com.phonetts.app.ModelStorage
import com.phonetts.app.diagnostics.OperationJournal
import com.phonetts.app.store.FilesDurableStore
import com.phonetts.core.download.DownloadStorageCap
import com.phonetts.core.download.SafePath
import com.phonetts.core.download.Sha256Verifier
import com.phonetts.core.download.hf.DiagnosticsEntry
import com.phonetts.core.download.hf.DiagnosticsKind
import com.phonetts.core.download.hf.DownloadStage
import com.phonetts.core.download.hf.DownloadDiagnosticsLog
import com.phonetts.core.download.hf.HfCatalog
import com.phonetts.core.download.hf.HfDownloadItem
import com.phonetts.core.download.hf.HfDownloadPlan
import com.phonetts.core.download.hf.HfResume
import com.phonetts.core.download.hf.OfflineErrorHint
import com.phonetts.core.download.hf.ResumeAction
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelSource
import com.phonetts.core.sideload.ModelImporter
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.ErrorLogEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads a Hugging Face repo's files into app-private storage, then hands the folder to the
 * tested core [ModelImporter] - which reads it, resolves it (auto-detect that fails closed, else
 * the user pick), and catalogs it. So a browsed model becomes usable with NO engine-specific code.
 *
 * Weights are streamed to disk (never held in memory) and downloads are **resumable**: each file
 * is fetched into its final path, so a fetch interrupted by a dropped connection or the app's
 * process being reclaimed mid-download continues from where it left off next time (HTTP `Range`),
 * and an already-complete file is skipped. The resume policy is the tested [HfResume] seam in
 * `:core`; this class only supplies the on-disk size and acts on the verdict. Cancellation is
 * cooperative - the caller cancels the coroutine and the partial file is left on disk so a later
 * retry resumes rather than restarts.
 *
 * HF ETags are not stable content hashes, so there is no manifest hash to check against for an
 * arbitrary BROWSED repo; integrity for those rests on HTTPS + the resolver refusing anything it
 * can't identify - that is a real, unavoidable constraint, not an oversight.
 *
 * A curated [com.phonetts.core.download.builtin.BuiltInModel], by contrast, names a fixed set of
 * files this project controls, so its [com.phonetts.core.download.hf.HfDownloadItem.expectedSha256]
 * CAN be (and, where a genuine hash was obtainable, IS) pinned ahead of time. [fetch] checks every
 * completed file against its item's [com.phonetts.core.download.hf.HfDownloadItem.expectedSha256]
 * when one is present, via [com.phonetts.core.download.Sha256Verifier] - deleting the file and
 * failing the download on a mismatch rather than silently loading a corrupted/tampered file. A
 * `null` hash (always the case for a browsed repo; only the case for a curated file whose real
 * hash could not be sourced) is treated honestly as "not verified", never as an implicit pass.
 *
 * A dropped connection mid-file ("Software caused connection abort", "unexpected end of stream",
 * a socket reset, a premature EOF) is common on flaky mobile networks and is NOT treated as a hard
 * failure: each file fetch is retried with exponential backoff (the resume logic above means a
 * retry continues from the partial file, not from scratch - see the private `fetch` function).
 * Only after the retries are exhausted, or for an obviously permanent error (HTTP 404/403, the
 * byte-cap guard), does this surface a failure - always naming the file and the reason, never a
 * bare URL (the previous behavior for e.g. sesame/csm-1b, whose surfaced "error" was literally a
 * `resolve/main/...` URL).
 */
class HfDownloader(
    private val filesDir: File,
    private val importer: ModelImporter,
    private val userAgent: Map<String, String> = HfCatalog.USER_AGENT,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    // The per-file guard is free-storage-based, not a fixed ceiling - a large model (a multi-GB
    // weights file) must download whenever it actually fits, only failing when it genuinely won't.
    // Injectable so the guard stays deterministic in tests.
    private val freeBytes: () -> Long = { StatFs(filesDir.path).availableBytes },
    val errorLog: DurableErrorLog = DurableErrorLog(FilesDurableStore(File(filesDir, FilesDurableStore.DIRECTORY_NAME))),
    private val clock: () -> Long = System::currentTimeMillis,
    private val journal: OperationJournal? = null,
) {
    val diagnosticsLog = DownloadDiagnosticsLog(errorLog)

    internal fun migrateDiagnostics(baseDir: File = filesDir) =
        diagnosticsLog.migrateFrom(File(baseDir, DIAGNOSTICS_LOG_FILENAME))

    /**
     * @param onBytesProgress cumulative bytes written across ALL of [items] so far, plus the
     * plan's total size in bytes - or `null` for the total when any item's size wasn't advertised
     * by the repo tree (spec: never present a fabricated total). Reported at most every
     * [BYTES_PROGRESS_STEP] bytes so a large weight file doesn't flood the caller's state updates.
     *
     * Issue #102: one bad file no longer kills the whole model. A per-item failure (retries
     * exhausted, see [fetch]) is caught here rather than left to propagate - what happens next
     * depends on [HfDownloadPlan.isEssentialPayload] for that item's path:
     * - a companion file (config/tokenizer/voice sample/...) is skipped: recorded to
     *   [diagnosticsLog] (so it's visible, never silently dropped) and the rest of the model keeps
     *   downloading;
     * - an actual weight file is NOT skippable - its failure is collected and, once every item has
     *   been attempted, fails the whole import with a message naming every missing weight file
     *   (never a guess, never a partially-working model imported as if it were whole).
     */
    suspend fun downloadAndImport(
        modelId: String,
        items: List<HfDownloadItem>,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
        onBytesProgress: (bytesDone: Long, bytesTotal: Long?) -> Unit = { _, _ -> },
        onInstalling: () -> Unit = {},
    ): ModelDescriptor =
        withContext(Dispatchers.IO) {
            val destination = ModelStorage.prepareDownload(filesDir, modelId)
            retainSource(destination, items)
            val bytesTotal = totalBytesOrNull(items)
            var priorBytes = 0L
            val missingEssentialFiles = linkedMapOf<String, IOException>()
            items.forEachIndexed { index, item ->
                // Defense-in-depth against path traversal (HfDownloadPlan already validates).
                SafePath.require(item.relativePath)
                val target = File(destination, item.relativePath)
                val base = priorBytes
                val partial = stagedFile(item, target)
                val entry = journal?.begin(
                    "model download", modelId,
                    "file=${item.relativePath} expectedBytes=${item.sizeBytes} onDisk=${actualSizeOnDisk(partial)} destination=${partial.path}",
                )
                val failure = entry.use {
                    fetchOrCaptureFailure(item, target, entry) { withinFile -> onBytesProgress(base + withinFile, bytesTotal) }
                        .also { failure -> if (failure != null) handleItemFailure(modelId, item, failure, missingEssentialFiles) }
                }
                priorBytes += if (failure == null) finalSizeOf(item, target) else actualSizeOnDisk(partial)
                onProgress(index + 1, items.size)
            }
            if (missingEssentialFiles.isNotEmpty()) throw RequiredFileMissingException(missingEssentialFiles)
            coroutineContext.ensureActive()
            onInstalling()
            importer.import(destination.absolutePath)
        }

    /** Minimum additional space implied by the known sizes and resumable files. Runs on IO. */
    fun exceedsStorageFor(modelId: String, items: List<HfDownloadItem>): Boolean {
        val destination = ModelStorage.modelDir(filesDir, modelId)
        val available = runCatching { DownloadStorageCap.capFor(freeBytes()) }.getOrNull() ?: return false
        var remaining = available
        for (item in items) {
            val size = item.sizeBytes ?: continue
            SafePath.require(item.relativePath)
            val target = stagedFile(item, File(destination, item.relativePath))
            val onDisk = if (target.isFile) target.length() else 0L
            val decision = HfResume.decide(onDisk, size)
            val required = when (decision.action) {
                ResumeAction.SKIP -> 0L
                ResumeAction.RESUME -> size - decision.offsetBytes
                ResumeAction.RESTART -> size
            }
            if (required > remaining) return true
            remaining -= required
        }
        return false
    }

    // Runs [fetch] for one item and turns a final (all-retries-exhausted) failure into a return
    // value instead of letting it propagate, so the loop above can decide essential-vs-not for
    // EVERY item rather than aborting on the first one. Cancellation is not a download failure -
    // it must keep propagating so the coroutine actually stops.
    private suspend fun fetchOrCaptureFailure(
        item: HfDownloadItem,
        target: File,
        entry: OperationJournal.Entry?,
        reportWithinFile: (Long) -> Unit,
    ): IOException? =
        try {
            val staging = stagedFile(item, target)
            fetch(item, staging, entry, reportWithinFile)
            if (staging != target && !staging.renameTo(target)) {
                throw StorageException("Could not publish verified download ${target.path}")
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e
        }

    private fun retainSource(destination: File, items: List<HfDownloadItem>) {
        val source = items.mapNotNull(HfDownloadItem::source).distinct().singleOrNull() ?: return
        if (!destination.isDirectory && !destination.mkdirs() && !destination.isDirectory) return
        val target = destination.resolve(ModelSource.FILE_NAME)
        val staged = destination.resolve(ModelSource.FILE_NAME + DirectoryBundleReader.DOWNLOAD_SUFFIX)
        try {
            staged.writeText(source.encode())
            if (!staged.renameTo(target)) throw IOException("Could not save repository metadata")
        } catch (error: IOException) {
            diagnosticsLog.record(DiagnosticsEntry(clock(), destination.name, DiagnosticsKind.FAILURE,
                error.message.orEmpty(), error.stackTraceToString(), DownloadStage.INSTALLATION))
        }
    }

    private fun stagedFile(item: HfDownloadItem, target: File): File {
        val staged = File(target.parentFile, target.name + DirectoryBundleReader.DOWNLOAD_SUFFIX)
        if (item.expectedSha256 == null || target.isFile && !staged.isFile) return target
        return staged
    }

    private fun handleItemFailure(
        modelId: String,
        item: HfDownloadItem,
        failure: IOException,
        missingEssentialFiles: MutableMap<String, IOException>,
    ) {
        val essential = item.expectedSha256 != null || HfDownloadPlan.isEssentialPayload(item.relativePath)
        if (essential) missingEssentialFiles[item.relativePath] = failure
        val detail = if (essential) failure.message.orEmpty() else "Skipped optional file. ${failure.message}"
        diagnosticsLog.record(
            DiagnosticsEntry(clock(), modelId, DiagnosticsKind.FAILURE, detail, failure.stackTraceToString(), when (failure) {
                is StorageException -> DownloadStage.INSTALLATION
                is DownloadVerificationException -> DownloadStage.VALIDATION
                else -> DownloadStage.TRANSFER
            }),
        )
    }

    // On failure the target may hold a partial (resumable) download or nothing at all - either way
    // its contribution to the running byte total is whatever genuinely landed, never the item's
    // advertised full size (that would over-report progress for a file that didn't actually finish).
    private fun actualSizeOnDisk(target: File): Long = if (target.isFile) target.length() else 0L

    // Null (rather than a partial sum) the moment any item's size is unknown - a partial total
    // would silently under-report how much there is left to fetch.
    private fun totalBytesOrNull(items: List<HfDownloadItem>): Long? {
        val sizes = items.map { it.sizeBytes }
        if (sizes.any { it == null }) return null
        return sizes.sumOf { it ?: 0L }
    }

    // Once a file is done, its contribution to the running total is its advertised size if known,
    // else whatever actually landed on disk (still exact - just not knowable in advance).
    private fun finalSizeOf(
        item: HfDownloadItem,
        target: File,
    ): Long = item.sizeBytes ?: if (target.isFile) target.length() else 0L

    // Resume-aware, retrying fetch of one file: skip if already complete, else (re)try a download
    // that resumes from whatever is currently on disk, backing off between attempts. The
    // resume/skip/restart decision is the tested core policy - re-consulted before EVERY attempt
    // (including retries), since a dropped connection can leave more bytes on disk than the
    // previous attempt started with.
    private suspend fun fetch(
        item: HfDownloadItem,
        target: File,
        entry: OperationJournal.Entry?,
        reportWithinFile: (Long) -> Unit,
    ) {
        val failures = mutableListOf<IOException>()
        var networkAttempts = 0
        var restart = false
        var partialResponses = 0
        var knownTotal = item.sizeBytes
        while (true) {
            val onDisk = actualSizeOnDisk(target)
            val decision = HfResume.decide(if (restart) 0L else onDisk, knownTotal)
            val alreadyComplete = decision.action == ResumeAction.SKIP
            val attempt = DownloadAttempt(item, target, decision.offsetBytes, networkAttempts, entry)
            attempt.expectedBytes = knownTotal
            try {
                if (!alreadyComplete) {
                    checkStorage(knownTotal?.minus(onDisk)?.coerceAtLeast(0L), attempt)
                    networkAttempts++
                    attempt.number = networkAttempts
                    downloadFile(item, target, decision.offsetBytes, attempt, reportWithinFile)
                    if (attempt.expectedBytes?.let { attempt.actualBytes < it } == true) {
                        knownTotal = attempt.expectedBytes
                        partialResponses++
                        if (partialResponses > MAX_CONTIGUOUS_RESPONSES) {
                            throw DownloadVerificationException("server returned too many partial response segments")
                        }
                        networkAttempts = 0
                        restart = false
                        continue
                    }
                }
                attempt.actualBytes = actualSizeOnDisk(target)
                reportWithinFile(attempt.actualBytes)
                attempt.checkpoint()
                verifyOrReject(item, target, attempt)
                coroutineContext.ensureActive()
                return
            } catch (cancelled: CancellationException) {
                if (entry != null) {
                    errorLog.record(
                        ErrorLogEntry(
                            clock(), OperationJournal.INTERRUPTION_SOURCE, "Download stopped",
                            subject = item.source?.repoId ?: target.name, operationId = entry.id,
                            detail = attempt.toString(), isFailure = false,
                        ),
                    )
                }
                throw cancelled
            } catch (failure: IOException) {
                attempt.actualBytes = attempt.actualBytes.takeIf { it > 0L } ?: actualSizeOnDisk(target)
                attempt.checkpoint()
                val described = describedFailure(item, failure, attempt)
                restart = decision.offsetBytes > 0L && resumeRejected(failure)
                val retryStaleFile = alreadyComplete && networkAttempts == 0 && attempt.checksum == "mismatch" && !target.exists()
                if (retryStaleFile) {
                    failures += described
                    continue
                }
                if (alreadyComplete || networkAttempts >= MAX_ATTEMPTS || (!restart && !isRetryable(failure, attempt))) {
                    failures.forEach(described::addSuppressed)
                    throw described
                }
                failures += described
            }
            delay(RETRY_BACKOFF_MS[networkAttempts - 1])
        }
    }

    private fun verifyOrReject(item: HfDownloadItem, target: File, attempt: DownloadAttempt) {
        val expected = item.expectedSha256 ?: return
        attempt.stage = "verifying checksum"
        attempt.checkpoint()
        attempt.checksum = "could not read downloaded file"
        val actual = target.inputStream().use { Sha256Verifier.hashHex(it) }
        attempt.checksum = if (Sha256Verifier.matches(actual, expected)) "matched" else "mismatch"
        attempt.actualSha256 = actual
        if (attempt.checksum == "matched") return
        val removed = target.delete()
        val failure = DownloadVerificationException("file does not match the pinned SHA-256")
        if (!removed) failure.addSuppressed(StorageException("could not remove rejected file: ${target.path}"))
        throw failure
    }

    private fun checkStorage(remainingBytes: Long?, attempt: DownloadAttempt): Long {
        attempt.stage = "checking free storage"
        val free = try {
            freeBytes()
        } catch (error: RuntimeException) {
            throw StorageException("could not determine available storage at ${filesDir.path}", error)
        }
        attempt.freeBytes = free
        val budget = DownloadStorageCap.capFor(free)
        if (DownloadStorageCap.exceedsFreeStorage(remainingBytes, free)) {
            throw StorageException("not enough free storage (needs ${remainingBytes} more bytes, $budget available for downloads)")
        }
        return budget
    }

    private suspend fun downloadFile(
        item: HfDownloadItem,
        target: File,
        resumeFrom: Long,
        attempt: DownloadAttempt,
        reportWithinFile: (Long) -> Unit,
    ) {
        attempt.stage = "creating download directory"
        val parent = checkNotNull(target.parentFile)
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw StorageException("could not create download directory: ${parent.path}")
        }
        attempt.stage = "opening HTTP connection"
        attempt.checkpoint()
        val connection = openConnection(item.url, resumeFrom)
        try {
            val responseCode = connection.responseCode
            attempt.httpStatus = responseCode
            attempt.responseHost = connection.url.host
            attempt.responseMetadata = RESPONSE_HEADERS.mapNotNull { key ->
                connection.getHeaderField(key)?.let { "$key=${it.take(250)}" }
            }.joinToString(" ")
            attempt.contentLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
            attempt.contentRange = connection.getHeaderField("Content-Range")
            attempt.checkpoint()
            if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                throw HttpStatusException(responseCode, connection.responseMessage)
            }
            val offset = if (responseCode == HttpURLConnection.HTTP_PARTIAL) resumeFrom else 0L
            attempt.expectedBytes = responseSize(connection, attempt.expectedBytes, offset, attempt)
            // A 200 response to Range restarts the transfer. Overwriting reclaims the old file,
            // so count only the additional storage this attempt needs before opening the output.
            checkStorage(attempt.expectedBytes?.minus(actualSizeOnDisk(target)), attempt)
            attempt.stage = "opening HTTP body"
            connection.inputStream.use { input ->
                attempt.stage = "opening destination file"
                openOutput(target, offset).use { output ->
                    val cap = checkStorage(attempt.expectedBytes?.minus(offset), attempt)
                    attempt.actualBytes = offset
                    copyCapped(input, output, attempt, cap, reportWithinFile)
                    attempt.stage = "closing destination file"
                }
            }
            attempt.stage = "validating byte count"
            val emptyRequiredFile = attempt.actualBytes == 0L && HfDownloadPlan.isEssentialPayload(item.relativePath)
            val responseEnd = attempt.responseEndBytes ?: attempt.expectedBytes
            if (emptyRequiredFile || responseEnd?.let { it != attempt.actualBytes } == true) {
                throw EOFException("incomplete HTTP body: expected end offset $responseEnd, reached ${attempt.actualBytes}")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun responseSize(
        connection: HttpURLConnection,
        expected: Long?,
        offset: Long,
        attempt: DownloadAttempt,
    ): Long? {
        attempt.stage = "validating HTTP headers"
        val contentLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
        attempt.contentLength = contentLength
        if (attempt.httpStatus == HttpURLConnection.HTTP_PARTIAL) {
            val range = connection.getHeaderField("Content-Range")
            attempt.contentRange = range
            val values = range?.let { CONTENT_RANGE.matchEntire(it)?.groupValues }
            val start = values?.get(1)?.toLongOrNull()
            val end = values?.get(2)?.toLongOrNull()
            val total = values?.get(3)?.toLongOrNull()
            if (start != offset || total == null || end == null || end !in offset until total ||
                (contentLength != null && contentLength != end - offset + 1) || (expected != null && expected != total)
            ) {
                throw InvalidRangeException("unexpected Content-Range for the requested offset $offset")
            }
            attempt.responseEndBytes = end + 1
            return total
        }
        if (expected != null && contentLength != null && expected != contentLength) {
            throw DownloadVerificationException("HTTP body length $contentLength does not match expected length $expected")
        }
        return expected ?: contentLength
    }

    private fun openOutput(target: File, offset: Long): FileOutputStream =
        try {
            FileOutputStream(target, offset > 0L)
        } catch (error: IOException) {
            throw StorageException("could not open the download destination", error)
        }

    private fun resumeRejected(error: IOException): Boolean =
        error is InvalidRangeException || (error is HttpStatusException && error.code == HTTP_RANGE_NOT_SATISFIABLE)

    private fun isRetryable(e: IOException, attempt: DownloadAttempt): Boolean =
        when (e) {
            is StorageException, is DownloadVerificationException, is InvalidRangeException -> false
            is HttpStatusException -> e.code !in NON_RETRYABLE_HTTP_CODES ||
                (e.code == HttpURLConnection.HTTP_FORBIDDEN && attempt.responseHost != attempt.requestHost)
            else -> true
        }

    // Always names the FILE and the REASON - never a bare URL (the sesame/csm-1b bug this fixes:
    // its surfaced "error" used to be exactly a `resolve/main/...` URL with no context).
    private fun describedFailure(
        item: HfDownloadItem,
        cause: IOException,
        attempt: DownloadAttempt,
    ): IOException {
        val raw = cause.message?.takeIf { it.isNotBlank() } ?: cause::class.simpleName ?: "unknown error"
        // A DNS/no-route failure (e.g. "Unable to resolve host …") reads as a plain "No internet
        // connection" line rather than the raw resolver text - a user drops off Wi-Fi far more often
        // than a repo file genuinely vanishes. A specific server/file error is left untouched.
        val reason = OfflineErrorHint.humanize(raw)
        val attemptsNote = if (attempt.number > 1) " (after ${attempt.number} attempts)" else ""
        return IOException("Couldn't download ${item.relativePath}: $reason$attemptsNote", cause).also {
            it.addSuppressed(IOException(attempt.toString()))
        }
    }

    private fun openConnection(
        url: String,
        resumeFrom: Long,
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true // resolve URLs redirect to the CDN
            useCaches = false // request a fresh signed redirect on every retry
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            userAgent.forEach { (key, value) -> setRequestProperty(key, value) }
            setRequestProperty("Accept-Encoding", "identity")
            if (resumeFrom > 0L) setRequestProperty("Range", "bytes=$resumeFrom-")
        }

    // Stream to disk with a hard byte cap so a malicious/misconfigured repo can't fill storage, and
    // a cooperative cancellation check each buffer so cancelling the coroutine stops the download
    // promptly (the partial file is intentionally left on disk to enable a later resume).
    // [reportWithinFile] is throttled to every BYTES_PROGRESS_STEP bytes (plus a final flush) so a
    // large weight file doesn't flood the caller with a callback every 8 KB buffer.
    private suspend fun copyCapped(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        attempt: DownloadAttempt,
        cap: Long,
        reportWithinFile: (Long) -> Unit,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var capRemaining = cap
        var sinceReport = 0L
        while (true) {
            coroutineContext.ensureActive()
            attempt.stage = "reading HTTP body"
            val read = input.read(buffer)
            if (read < 0) break
            attempt.receivedBytes += read
            if (read > capRemaining) throw StorageException("not enough free storage to finish this download")
            val responseEnd = attempt.responseEndBytes ?: attempt.expectedBytes
            if (responseEnd?.let { attempt.actualBytes + read > it } == true) {
                throw DownloadVerificationException("HTTP body exceeds the expected byte count")
            }
            attempt.stage = "writing destination file"
            try {
                output.write(buffer, 0, read)
            } catch (error: IOException) {
                throw StorageException("could not write download to disk", error)
            }
            attempt.actualBytes += read
            capRemaining -= read
            sinceReport += read
            if (sinceReport >= BYTES_PROGRESS_STEP) {
                reportWithinFile(attempt.actualBytes)
                capRemaining = checkStorage(null, attempt)
                attempt.checkpointProgress()
                sinceReport = 0L
            }
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 30_000
        private const val BUFFER_SIZE = 8192
        private const val BYTES_PROGRESS_STEP = 256L * 1024 // throttle progress callbacks to every 256 KB
        private const val DIAGNOSTICS_LOG_FILENAME = "hf_download_diagnostics.json"

        // 1 initial attempt + up to 3 retries, backing off ~1s/2s/4s between them so a resumable
        // partial file has time for a flaky connection/CDN edge to recover before trying again.
        private const val MAX_ATTEMPTS = 4
        private const val MAX_CONTIGUOUS_RESPONSES = 128
        private val RETRY_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L)
        private val RESPONSE_HEADERS = listOf("Content-Type", "Content-Encoding", "Accept-Ranges", "ETag",
            "Last-Modified", "Retry-After", "X-Request-Id", "Via")
        private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""")

        // 404 the file genuinely doesn't exist, 403 access is denied - waiting and retrying changes
        // neither answer. Any other status (a 5xx from an overloaded/flaky edge, 429 rate limiting,
        // ...) is treated as transient and retried.
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private val NON_RETRYABLE_HTTP_CODES = setOf(401, 403, 404, HTTP_RANGE_NOT_SATISFIABLE)
    }
}

/** A non-2xx HTTP response for a repo file fetch. [code] drives the retry decision (404/403 are
 * permanent - see [HfDownloader.isRetryable] - anything else, e.g. a 5xx, is treated as transient). */
private class HttpStatusException(val code: Int, statusMessage: String?) :
    IOException("HTTP $code${statusMessage?.let { " $it" } ?: ""}")

private class StorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

private class DownloadVerificationException(message: String) : IOException(message)

private class InvalidRangeException(message: String) : IOException(message)

internal class RequiredFileMissingException(failures: Map<String, IOException>) : IOException(
    failures.values.joinToString("\n") { it.message.orEmpty() },
    failures.values.first(),
) {
    init {
        failures.values.drop(1).forEach(::addSuppressed)
    }
}

private class DownloadAttempt(
    item: HfDownloadItem,
    private val target: File,
    private val requestedOffset: Long,
    var number: Int,
    private val entry: OperationJournal.Entry?,
) {
    var stage = "checking existing file"
    var httpStatus: Int? = null
    var expectedBytes = item.sizeBytes
    var responseEndBytes: Long? = null
    var actualBytes = 0L
    var receivedBytes = 0L
    val requestHost: String = URL(item.url).host
    var responseHost: String? = null
    var responseMetadata: String? = null
    private var lastCheckpointAt = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    fun checkpoint() {
        entry?.checkpoint(toString())
        lastCheckpointAt = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    }

    fun checkpointProgress() {
        if (java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) - lastCheckpointAt >= 5_000) checkpoint()
    }
    var freeBytes: Long? = null
    var contentLength: Long? = null
    var contentRange: String? = null
    private val expectedSha256 = item.expectedSha256
    var actualSha256: String? = null
    var checksum = if (expectedSha256 == null) "unpinned" else "not reached"

    override fun toString(): String =
        "attempt=$number stage=$stage HTTP=${httpStatus ?: "no response"} requestedOffset=$requestedOffset " +
            "file=${target.path} expectedBytes=$expectedBytes actualBytes=$actualBytes receivedThisResponse=$receivedBytes freeBytes=$freeBytes " +
            "host=$responseHost contentLength=$contentLength contentRange=$contentRange $responseMetadata " +
            "checksum=$checksum expectedSHA256=$expectedSha256 actualSHA256=$actualSha256"
}
