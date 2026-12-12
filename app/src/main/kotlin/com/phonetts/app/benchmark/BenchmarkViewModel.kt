package com.phonetts.app.benchmark

import com.phonetts.core.audio.InvalidSpeechException
import com.phonetts.core.metrics.BenchmarkProfile
import com.phonetts.core.metrics.BenchmarkTestContext
import com.phonetts.core.metrics.SynthesisContext
import com.phonetts.core.metrics.SynthesisFailure
import com.phonetts.core.metrics.SynthesisOperation
import com.phonetts.core.registry.InferencePhase
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.AppGraph
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.download.hf.ModelSpeedEstimate
import com.phonetts.core.download.builtin.BuiltInCatalog
import com.phonetts.core.download.builtin.PiperVoicesIndex
import com.phonetts.core.format.ByteFormat
import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.metrics.BenchmarkEta
import com.phonetts.core.metrics.BenchmarkMetrics
import com.phonetts.core.metrics.BenchmarkProgress
import com.phonetts.core.metrics.BenchmarkHistory
import com.phonetts.core.metrics.BenchmarkRecord
import com.phonetts.core.metrics.ModelBenchmark
import com.phonetts.app.ui.pickers.modelPerformance
import com.phonetts.core.metrics.RtfEstimator
import com.phonetts.core.metrics.RtfResult
import com.phonetts.core.metrics.ThermalRegressionDetector
import com.phonetts.core.metrics.WordCounter
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.registry.ModelUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NANOS_PER_SECOND = 1_000_000_000.0

/**
 * Drives the Benchmarks screen: measure every downloaded model's real generation speed on the same
 * phrase and lay the numbers side by side. Reuses the metrics seam ([RtfEstimator]) that measures a
 * real `synthesize()` run - never a guessed RTF - and the one-engine-at-a-time [EngineManager], so a
 * benchmark run is just the sample loop timed. Model facts (voice, params, sample rate, and now the
 * peak-RAM estimate) all come from each [ModelDescriptor]; nothing here is hardcoded per model.
 *
 * Two power-user features ride along:
 *  - issue #38: each row shows the estimated peak RAM, and a real observed peak is recorded after the
 *    run to refine future estimates.
 *  - issue #39: each run is appended to a persisted history, and an off-by-default toggle
 *    ([toggleHistory]) reveals a thermal-regression note ("~Nx slower than last time"). It is OFF by
 *    default so casual users aren't confused by normal run-to-run variance.
 *
 * Issue #14 extends each row with: time to first audio (TTFA), the model-load time paid before
 * synthesis even starts (timed around [com.phonetts.core.registry.EngineManager.switchTo]), and a
 * snapshot of this process's RAM footprint against the device's available RAM at run time - all
 * carried in [BenchmarkMetrics] (:core, so the derived math is unit-tested, not re-derived here).
 *
 * Issue #131 follow-up: this screen's sort key/direction, name query, and "show history" toggle are
 * seeded from [graph]'s `sessionState.benchmark()` at construction ([initialUiState]) and written
 * back on every change (each setter's [persistBenchmark] call) - unlike [com.phonetts.app.manage.
 * ModelManagementViewModel], no new constructor parameter or call-site change is needed here, since
 * this class already takes the whole [AppGraph] and `AppGraph.sessionState` already exists. Before
 * this, [com.phonetts.core.session.SessionStateStore.benchmark]/`.updateBenchmark` were fully unit-
 * tested in isolation but never called from anywhere in `:app` - the exact "built but never wired"
 * defect issue #131 tracks. A restored sort key this build no longer has (an enum value renamed) is
 * DROPPED for the default (see [restoreSortKey]) rather than applied blind - this screen has no
 * filter that can go "stuck empty" the way Manage's engine filter can (a bad sort key here just
 * reorders the same rows), but it must still never crash on a garbage stored value.
 */
class BenchmarkViewModel(private val graph: AppGraph) : ViewModel() {
    /** One model's measured result (or a failure), ready to render in the table and copy out. */
    data class Row(
        val displayName: String,
        val ok: Boolean,
        val realTimeFactor: Double = 0.0,
        val audioSeconds: Double = 0.0,
        val wallSeconds: Double = 0.0,
        /** Estimated peak RAM in bytes (null = unknown), shown alongside speed (issue #38). */
        val peakRamBytes: Long? = null,
        /** A thermal-regression note vs the last benchmark, shown only when history is on (issue #39). */
        val regressionNote: String? = null,
        val error: String? = null,
        /**
         * TTFA / model-load time / RAM footprint for this run (issue #14), or null on a failed run
         * where nothing beyond the failure itself was measured. All the honesty logic (what counts as
         * "unknown" rather than a guess) lives in [BenchmarkMetrics] - this only carries the result.
         */
        val metrics: BenchmarkMetrics? = null,
        val modelId: String = "",
        val engineId: String = "",
        val voiceId: String = "",
        val errorDetails: String? = null,
        val test: BenchmarkTestContext? = null,
        val shareableFailure: String? = null,
    )

    /** How the results table is ordered (issue #115). Each key maps to a comparable Row field. */
    enum class SortKey(val label: String) {
        NAME("Name"),
        RTF("Speed (RTF)"),
        RAM("Est. RAM"),
    }

    /** The chosen sort key and direction (issue #115). */
    data class Sort(val key: SortKey, val ascending: Boolean) {
        companion object {
            val DEFAULT = Sort(SortKey.NAME, ascending = true)
        }
    }

    data class UiState(
        val running: Boolean = false,
        val stopping: Boolean = false,
        val status: String? = null,
        val rows: List<Row> = emptyList(),
        /** OFF by default: the power-user history/regression view is hidden until the user opts in. */
        val showHistory: Boolean = false,
        /** Live "elapsed / estimated-total, remaining left" for the current run (issue #116); null when idle. */
        val progress: BenchmarkProgress? = null,
        /** Sort key/direction for the results table (issue #115). */
        val sort: Sort = Sort.DEFAULT,
        /** Case-insensitive name filter for the results table (issue #115); blank shows everything. */
        val query: String = "",
    )

    private var runJob: Job? = null
    private val mutableState = MutableStateFlow(initialUiState())
    val state: StateFlow<UiState> = mutableState.asStateFlow()

    /**
     * The sort/query/history-visibility this screen starts with (issue #131) - restored from
     * `graph.sessionState.benchmark()`. A blank/never-saved document (or, in a plain unit test that
     * hands this class a graph with no session history) falls through to [UiState]'s own defaults.
     */
    private fun initialUiState(): UiState {
        val saved = graph.sessionState.benchmark()
        return UiState(
            sort = Sort(key = restoreSortKey(saved.sortKey), ascending = saved.ascending),
            query = saved.query,
            showHistory = saved.filters[FILTER_SHOW_HISTORY].toBoolean(),
        )
    }

    // Fail-closed (issue #131): a sort key this build's SortKey enum no longer has - renamed,
    // removed - falls back to the default rather than crashing or leaving the table unsorted by a
    // null key. Mirrors ModelManagementViewModel.restoreSortKey's rationale for the same reason.
    private fun restoreSortKey(raw: String?): SortKey = SortKey.entries.find { it.name == raw } ?: Sort.DEFAULT.key

    // Mirrors the just-updated [mutableState] into the session store (issue #131) - called from
    // every setter below. `String?.toBoolean()` treats anything other than the literal "true"
    // (including null, garbage, or an absent key) as false, so this can never crash on a corrupt
    // stored value either.
    private fun persistBenchmark() {
        val current = mutableState.value
        graph.sessionState.updateBenchmark {
            it.copy(
                sortKey = current.sort.key.name,
                ascending = current.sort.ascending,
                query = current.query,
                filters = mapOf(FILTER_SHOW_HISTORY to current.showHistory.toString()),
            )
        }
    }

    /** Reveal or hide the persisted-history / thermal-regression view (issue #39). Off by default. */
    fun toggleHistory() {
        mutableState.update { it.copy(showHistory = !it.showHistory) }
        persistBenchmark()
    }

    /** Choose which column the results table is sorted by (issue #115). */
    fun setSortKey(key: SortKey) {
        mutableState.update { it.copy(sort = it.sort.copy(key = key)) }
        persistBenchmark()
    }

    /** Flip the sort between ascending and descending (issue #115). */
    fun toggleSortDirection() {
        mutableState.update { it.copy(sort = it.sort.copy(ascending = !it.sort.ascending)) }
        persistBenchmark()
    }

    /** Update the name filter applied to the results table (issue #115). */
    fun setQuery(query: String) {
        mutableState.update { it.copy(query = query) }
        persistBenchmark()
    }

    /**
     * Benchmark every downloaded model in turn, updating the table as each finishes. Loads one
     * engine at a time (EngineManager.switchTo unloads the previous - one engine in memory), times a
     * real synthesis of [BENCH_PHRASE], and records the measured RTF. Best-effort: a model that fails
     * to load/generate becomes a failed row, not a fatal error.
     */
    internal val catalogRevision = graph.catalog.revision
    internal val benchmarkRevision = graph.benchmarkHistory.revision
    internal fun modelsForPicker() = graph.catalog.list().map { model ->
        model.copy(displayName = model.benchmarkDisplayName(), voices = model.voices.filter { it.id == model.defaultVoiceId })
    }
    internal fun performance(models: List<ModelDescriptor>) = graph.benchmarkHistory.modelPerformance(models, graph.deviceName, graph.synthesisHistory)

    fun run() = startRun(null)

    fun benchmarkMissing() = startRun(benchmarkIds { it.currentRtf == null && !it.failed })

    fun retest(modelId: String) = startRun(setOf(modelId))

    fun retryFailures() = startRun(benchmarkIds { it.failed })

    fun runSelected(modelIds: Set<String>) = startRun(modelIds)

    private fun benchmarkIds(accept: (BenchmarkHistory.Outcome) -> Boolean): Set<String> =
        graph.catalog.list().filter { accept(graph.benchmarkHistory.outcome(ModelBenchmark.key(it), graph.deviceName)) }
            .map { it.modelId }.toSet()

    fun cancel() {
        if (!state.value.running || state.value.stopping) return
        mutableState.update { it.copy(stopping = true, status = "Stopping after inference cleanup…") }
        runJob?.cancel()
    }

    private fun startRun(modelIds: Set<String>?) {
        if (mutableState.value.running) return
        mutableState.update { it.copy(running = true, status = "Preparing benchmarks…", progress = null) }
        runJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val models = withContext(Dispatchers.IO) { graph.modelManager.usage(modelIds) }
                if (models.isEmpty()) {
                    val message = if (modelIds == null) "Download a model to benchmark" else "No models in this benchmark group"
                    mutableState.update { it.copy(status = message) }
                    return@launch
                }
                val perModelSeconds = models.map {
                    val words = WordCounter.count(BenchmarkProfile.forModel(it.descriptor).text)
                    estimatedSeconds(words, it)
                }
                val startMillis = System.currentTimeMillis()
                mutableState.update {
                    it.copy(
                        progress = BenchmarkEta.progress(startMillis, startMillis, perModelSeconds, completedModels = 0),
                    )
                }
                runBenchmarks(models, perModelSeconds, startMillis)
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(status = "Benchmark cancelled") }
                throw cancelled
            } finally {
                mutableState.update { it.copy(running = false, stopping = false) }
            }
        }
        runJob?.start()
    }

    private suspend fun runBenchmarks(
        models: List<ModelUsage>,
        perModelSeconds: List<Double>,
        startMillis: Long,
    ) = coroutineScope {
        val completed = mutableListOf<Row>()
        val ticker = launch {
            while (isActive) {
                publishProgress(perModelSeconds, startMillis, completed.size)
                delay(PROGRESS_TICK_MILLIS)
            }
        }
        try {
            models.forEachIndexed { index, model ->
                currentCoroutineContext().ensureActive()
                val descriptor = model.descriptor
                mutableState.update {
                    it.copy(status = "Benchmarking ${index + 1}/${models.size} · ${descriptor.benchmarkDisplayName()}")
                }
                val result = benchmarkOne(descriptor).copy(
                    modelId = descriptor.modelId,
                    engineId = descriptor.engineId,
                    voiceId = descriptor.defaultVoiceId,
                )
                completed += result
                mutableState.update { state ->
                    val retained = state.rows.filterNot { it.modelId == result.modelId }
                    state.copy(rows = retained + result)
                }
                publishProgress(perModelSeconds, startMillis, completed.size)
            }
            val succeeded = completed.count { it.ok }
            val elapsed = (System.currentTimeMillis() - startMillis).coerceAtLeast(0L) / 1_000.0
            mutableState.update {
                it.copy(status = "$succeeded passed · ${completed.size - succeeded} failed · ${BenchmarkEta.formatClock(elapsed)}")
            }
        } finally {
            ticker.cancel()
            publishProgress(perModelSeconds, startMillis, completed.size)
        }
    }

    // Up-front estimate for one model: its estimated real-time multiple (from the existing
    // ModelSpeedEstimator, keyed off on-disk size + the model's own asset file names as precision
    // hints, the same signal InstalledModelFacts uses - no per-model literal) fed into [BenchmarkEta].
    private fun estimatedSeconds(
        wordCount: Int,
        model: ModelUsage,
    ): Double {
        val speed = ModelSpeedEstimate.from(model.sizeBytes, model.descriptor.assetPaths.keys.toList())
        return BenchmarkEta.estimateModelSeconds(wordCount, speed.realtimeMultiple)
    }

    // Recompute the live progress from the current finished-model count and the wall clock, and push
    // it into state. The clock is read here and handed to the pure helper (seam style); [BenchmarkEta]
    // never reads it itself.
    private fun publishProgress(
        perModelSeconds: List<Double>,
        startMillis: Long,
        completed: Int,
    ) {
        val progress = BenchmarkEta.progress(startMillis, System.currentTimeMillis(), perModelSeconds, completed)
        mutableState.update { it.copy(progress = progress) }
    }

    private suspend fun benchmarkOne(descriptor: ModelDescriptor): Row {
        val estimatedRam = graph.resourceUsageStore.peakRamEstimate(descriptor)
        val profile = BenchmarkProfile.forModel(descriptor)
        val params = SynthesisParams(descriptor.parameters.associate { it.id to it.default })
        val context = SynthesisContext.of(descriptor, descriptor.defaultVoiceId, SynthesisOperation.BENCHMARK, params)
            .copy(language = profile.selectedLanguage, profile = profile.id)
        var tested = descriptor
        var loading = true
        var observedProcessBytes: Long? = null
        var availableBytes: Long? = null
        return try {
            val (loadSeconds, result) = withContext(Dispatchers.IO) {
                var loadStart = System.nanoTime()
                graph.engineManager.withSynthesis(
                    descriptor, context,
                    onPhase = { phase ->
                        if (phase == InferencePhase.GENERATING) loading = false
                    },
                    onPrepared = {
                        tested = it
                        loadStart = System.nanoTime()
                    },
                ) { engine ->
                    val elapsed = (System.nanoTime() - loadStart) / NANOS_PER_SECOND
                    val measured = RtfEstimator.estimate(engine, descriptor.defaultVoiceId, params, profile.text, descriptor.sampleRate)
                    if (!measured.isPlausibleSpeech || measured.audioSecondsProduced < profile.minimumAudioSeconds ||
                        !measured.realTimeFactor.isFinite() || measured.realTimeFactor <= 0.0
                    ) {
                        throw InvalidSpeechException(
                            "Produced %.2f s of audio for the %s sample".format(measured.audioSecondsProduced, profile.sampleLanguage),
                        )
                    }
                    observedProcessBytes = graph.processMemoryBytes().takeIf { it > 0L }
                    availableBytes = graph.availableRamBytes().takeIf { it > 0L }
                    elapsed to measured
                }
            }
            successRow(
                tested, loadSeconds, result, testContext(tested, profile, context).copy(modelLoadSeconds = loadSeconds),
                observedProcessBytes, availableBytes,
            )
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            currentCoroutineContext().ensureActive()
            val test = testContext(tested, profile, context).copy(failure = SynthesisFailure.classify(error, loading))
            failureRow(tested, estimatedRam, error, test)
        }
    }

    private fun testContext(
        descriptor: ModelDescriptor, profile: BenchmarkProfile, context: SynthesisContext,
    ) = BenchmarkTestContext(
        profile = profile.id,
        sampleLanguage = profile.sampleLanguage,
        voiceLanguage = profile.selectedLanguage,
        voiceId = descriptor.defaultVoiceId,
        modelId = descriptor.modelId,
        engineId = descriptor.engineId,
        repository = descriptor.source?.repoId,
        revision = descriptor.source?.revision,
        variant = descriptor.source?.variant,
        installation = ModelBenchmark.installationKey(descriptor),
        parameters = context.parameters,
        sampleRate = descriptor.sampleRate,
    )

    private fun successRow(
        descriptor: ModelDescriptor,
        modelLoadSeconds: Double,
        result: RtfResult,
        test: BenchmarkTestContext,
        observedProcessBytes: Long?,
        availableBytes: Long?,
    ): Row {
        observedProcessBytes?.let { graph.resourceUsageStore.recordPeakRam(descriptor.modelId, it) }

        val metrics =
            BenchmarkMetrics(
                rtf = result,
                modelLoadSeconds = modelLoadSeconds,
                processMemoryBytes = observedProcessBytes,
                availableRamBytes = availableBytes,
            )

        return Row(
            displayName = descriptor.benchmarkDisplayName(),
            ok = true,
            realTimeFactor = result.realTimeFactor,
            audioSeconds = result.audioSecondsProduced,
            wallSeconds = result.wallClockElapsedSeconds,
            peakRamBytes = graph.resourceUsageStore.peakRamEstimate(descriptor),
            regressionNote = recordAndDetect(descriptor, result.realTimeFactor, test),
            test = test,
            metrics = metrics,
        )
    }

    private suspend fun failureRow(
        descriptor: ModelDescriptor,
        estimatedRam: Long?,
        error: Throwable,
        test: BenchmarkTestContext,
    ): Row {
        if (error is CancellationException) throw error
        val key = ModelBenchmark.key(descriptor)
        val message = graph.durableErrorLog.persistFailure(
            "benchmark", error, FailureContext.GENERATING, "${descriptor.displayName} (${descriptor.modelId}), voice=${descriptor.defaultVoiceId}",
        )
        currentCoroutineContext().ensureActive()
        graph.benchmarkHistory.recordFailure(key, graph.deviceName, nextAttemptMillis(key), test)
        return Row(
            displayName = descriptor.benchmarkDisplayName(),
            ok = false,
            peakRamBytes = estimatedRam,
            error = message,
            test = test,
            errorDetails = error.stackTraceToString(),
            shareableFailure = when (error) {
                is InvalidSpeechException -> error.message
                else -> error.javaClass.simpleName
            },
        )
    }

    // Append this run to the persisted history and flag if it is much slower than the last (issue #39).
    private fun recordAndDetect(
        descriptor: ModelDescriptor,
        rtf: Double,
        test: BenchmarkTestContext,
    ): String? {
        val device = graph.deviceName
        val key = ModelBenchmark.key(descriptor)
        graph.benchmarkHistory.record(BenchmarkRecord(key, device, nextAttemptMillis(key), rtf, test))
        val history = graph.benchmarkHistory.history(key, device)
        val regression = ThermalRegressionDetector.detect(history) ?: return null
        return "~%.1fx slower than your last benchmark - likely thermal throttling".format(regression.slowdownRatio)
    }

    private fun nextAttemptMillis(key: String): Long {
        val past = graph.benchmarkHistory.outcome(key, graph.deviceName)
        val last = maxOf(past.latestSuccess?.timestampMillis ?: -1L, past.latestFailureMillis ?: -1L)
        val now = System.currentTimeMillis()
        return maxOf(now, last + 1)
    }

    /** The results as a Markdown table, for the "Copy results" button (paste into an issue/notes). */
    fun resultsAsMarkdown(): String {
        val columns = listOf("Model", "Tested identity", "Profile", "Outcome", "RTF", "Throughput",
            "Audio (s)", "Generation (s)", "TTFA (s)", "Load (s)", "RAM used", "Available RAM", "Est. peak RAM")
        val body = state.value.rows.joinToString("\n", transform = ::markdownRow)
        return "${markdownCells(columns)}\n${markdownCells(columns.map { "---" })}\n$body\n\n" +
            "_RTF below 1 means faster than real-time. Compare runs with the same sample profile._"
    }

    private fun markdownCells(fields: List<String>): String =
        fields.joinToString(" | ", "| ", " |") { it.replace("|", "\\|").replace(Regex("[\\r\\n]+"), " ") }

    private fun markdownRow(row: Row): String = markdownCells(listOf(
        row.displayName,
        row.identity(),
        row.profileLabel(),
        if (row.ok) "Passed" else listOfNotNull(row.test?.failure?.label ?: "Failed", row.shareableFailure).joinToString(" · "),
        if (row.ok) fmt(row.realTimeFactor) else "—",
        if (row.ok && row.realTimeFactor > 0) "${fmt(1.0 / row.realTimeFactor)}×" else "—",
        if (row.ok) fmt(row.audioSeconds) else "—",
        if (row.ok) fmt(row.wallSeconds) else "—",
        optionalFmt(row.metrics?.timeToFirstAudioSeconds),
        optionalFmt(row.metrics?.modelLoadSeconds),
        ramText(row.metrics?.processMemoryBytes),
        ramText(row.metrics?.availableRamBytes),
        ramText(row.peakRamBytes),
    ))

    private fun fmt(value: Double): String = "%.2f".format(value)

    private fun optionalFmt(value: Double?): String = value?.let { fmt(it) } ?: "unknown"

    private fun ramText(bytes: Long?): String = bytes?.let { "~${ByteFormat.format(it)}" } ?: "unknown"

    companion object {
        // Multiple sentences on purpose (issue: TTFA == total Gen time): AbstractVoiceEngine emits
        // one Flow<FloatArray> chunk per TextChunker sentence (spec §8), and RtfEstimator measures
        // TTFA at the FIRST emitted chunk vs total elapsed at the LAST - both correct (see
        // RtfEstimatorTest). But a single-sentence phrase can only ever produce one chunk, so TTFA
        // and total generation time are mathematically forced to be identical no matter how correct
        // the measurement code is. Three sentences exercise the actual streaming/chunking path so the
        // benchmark table shows a real TTFA distinct from total Gen time, as issue #14 intends.
        const val BENCH_PHRASE = BenchmarkProfile.ENGLISH
        private const val PROGRESS_TICK_MILLIS = 1_000L

        // Persisted-filter map key (issue #131) - see [persistBenchmark]/[initialUiState]. A plain
        // string key into the session store's ListViewSession.filters map, same encoding rationale
        // as ModelManagementViewModel's own filter keys.
        private const val FILTER_SHOW_HISTORY = "showHistory"

        /**
         * The rows to actually show, filtered by [query] (case-insensitive name match) and ordered by
         * [sort] (issue #115). Failed rows always sink to the bottom regardless of direction - they
         * have no measured figures to rank meaningfully - so the sort only reorders successful rows.
         * Pure, so it can be called straight from the composable on the collected state.
         */
        fun visibleRows(
            rows: List<Row>,
            sort: Sort,
            query: String,
        ): List<Row> {
            val needle = query.trim()
            val filtered = rows.filter { row ->
                needle.isEmpty() || listOf(row.displayName, row.modelId, row.engineId, row.test?.repository.orEmpty())
                    .any { it.contains(needle, ignoreCase = true) }
            }
            val (ok, failed) = filtered.partition { it.ok }
            val sorted = ok.sortedWith(rowComparator(sort.key))
            val ordered = if (sort.ascending) sorted else sorted.reversed()
            return ordered + failed
        }

        private fun rowComparator(key: SortKey): Comparator<Row> =
            when (key) {
                SortKey.NAME -> compareBy { it.displayName.lowercase() }
                SortKey.RTF -> compareBy { it.realTimeFactor }
                SortKey.RAM -> compareBy { it.peakRamBytes ?: Long.MAX_VALUE }
            }
    }
}

internal fun BenchmarkViewModel.Row.identity(): String = listOfNotNull(
    engineId, modelId, test?.repository?.takeIf { repositoryIdentifier.matches(it) },
    test?.revision?.takeIf { revisionIdentifier.matches(it) }?.let { "revision $it" },
    test?.variant?.takeIf { variantIdentifier.matches(it) }?.let { "variant $it" },
    "speaker $voiceId", test?.installation?.take(16),
).filter(String::isNotBlank).joinToString(" · ")

internal fun BenchmarkViewModel.Row.profileLabel(): String = test?.let {
    val settings = it.parameters.entries.joinToString(", ") { (name, value) -> "$name=$value" }
    listOfNotNull(it.profile, "voice locale ${it.voiceLanguage ?: "unknown"}",
        it.sampleRate?.let { rate -> "$rate Hz" }, settings.takeIf(String::isNotBlank)).joinToString(" · ")
} ?: "Unknown profile"

private val repositoryIdentifier = Regex("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)?")
private val revisionIdentifier = Regex("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*")
private val variantIdentifier = Regex("[A-Za-z0-9._+= -]+")

private val piperVoiceKey = Regex("([a-z]{2,3}_[A-Z]{2})-([a-z0-9_]+)-(x_low|low|medium|high)")

private fun ModelDescriptor.benchmarkDisplayName(): String {
    val raw = displayName.trim()
    val identifier = raw.substringAfter(" - ")
    val genericNames = setOf("model", "default", "weights", "model.onnx")
    if (raw.isNotEmpty() && identifier.lowercase(java.util.Locale.ROOT) !in genericNames) return raw

    val curated = BuiltInCatalog.ALL.firstOrNull {
        it.id == modelId && it.repoId == source?.repoId && it.revision == source?.revision && source?.variant == null
    }
    curated?.let { return it.displayName }

    if (source?.repoId == PiperVoicesIndex.REPO_ID) {
        piperVoiceKey.matchEntire(defaultVoiceId)?.destructured?.let { (locale, speaker, quality) ->
            return "$speaker ($locale, $quality)"
        }
    }
    return source?.repoId?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: raw.ifBlank { modelId }
}
