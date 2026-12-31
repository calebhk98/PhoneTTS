package com.phonetts.core.metrics

import com.phonetts.core.prefs.PreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BenchmarkTestContext(
    val profile: String,
    val sampleLanguage: String,
    val voiceLanguage: String?,
    val voiceId: String,
    val modelId: String,
    val engineId: String,
    val repository: String? = null,
    val revision: String? = null,
    val variant: String? = null,
    val installation: String? = null,
    val failure: SynthesisFailure? = null,
    val parameters: Map<String, String> = emptyMap(),
    val sampleRate: Int? = null,
    val modelLoadSeconds: Double? = null,
)

/** One persisted benchmark sample (issue #39): which engine, on which device, when, and the measured RTF. */
data class BenchmarkRecord(
    val engineId: String,
    val device: String,
    val timestampMillis: Long,
    val realTimeFactor: Double,
    val test: BenchmarkTestContext? = null,
) {
    init {
        require(engineId.isNotBlank()) { "engineId must not be blank" }
        require(device.isNotBlank()) { "device must not be blank" }
        require(timestampMillis >= 0L) { "timestampMillis must not be negative" }
        require(realTimeFactor.isFinite() && realTimeFactor >= 0.0) { "realTimeFactor must be finite and non-negative" }
    }
}

/**
 * Persists [RtfEstimator] measurements over time (issue #39), keyed by engine+device, via an
 * injected [PreferenceStore] - mirrors [com.phonetts.core.prefs.DocumentMemory]. It does NOT change
 * how [RtfEstimator] measures; it only stores the number the estimator already produced, so a later
 * run can be compared against earlier ones ([ThermalRegressionDetector]) to spot "this engine is now
 * much slower than last time" - the tell-tale of thermal throttling on a no-NPU phone.
 *
 * User-started standardized benchmarks persist outcomes whether or not the trend view is open.
 * Malformed records are skipped while reading history.
 */
class BenchmarkHistory(private val store: PreferenceStore) {
    data class Outcome(val latestSuccess: BenchmarkRecord?, val latestFailureMillis: Long?) {
        val failed: Boolean get() = latestFailureMillis?.let { it >= (latestSuccess?.timestampMillis ?: -1L) } == true
        val current: BenchmarkRecord? get() = latestSuccess?.takeUnless { failed }
        val currentRtf: Double? get() = current?.realTimeFactor?.takeIf { it.isFinite() && it > 0.0 }
    }

    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    fun notifyObservationsChanged() {
        changes.update { it + 1 }
    }

    /** Appends [record] to the saved history for its engine+device, trimming to the most recent [MAX_SAMPLES]. */
    @Synchronized
    fun record(record: BenchmarkRecord) {
        val kept =
            (history(record.engineId, record.device) + record)
                .sortedBy { it.timestampMillis }
                .takeLast(MAX_SAMPLES)
        val serialized = kept.joinToString(RECORD_SEPARATOR, transform = ::encode)
        store.putString(key(record.engineId, record.device), serialized)
        addToIndex(record.engineId, record.device)
        changes.update { it + 1 }
    }

    /** Persist the outcome independently so a failure cannot erase a past successful sample. */
    @Synchronized
    fun recordFailure(
        seriesKey: String,
        device: String,
        timestampMillis: Long,
        test: BenchmarkTestContext? = null,
    ) {
        require(timestampMillis >= 0L)
        val previous = failureTimestamp(seriesKey, device)
        if (previous == null || timestampMillis >= previous) {
            val retainedTest = test ?: failureTest(seriesKey, device)?.takeIf { timestampMillis == previous }
            store.putString(failureKey(seriesKey, device), encodeAttempt(timestampMillis.toString(), retainedTest))
        }
        addToIndex(seriesKey, device)
        changes.update { it + 1 }
    }

    fun latestAttemptFailed(
        seriesKey: String,
        device: String,
    ): Boolean = outcome(seriesKey, device).failed

    @Synchronized
    fun outcome(
        seriesKey: String,
        device: String,
    ): Outcome = Outcome(history(seriesKey, device).lastOrNull(), failureTimestamp(seriesKey, device))

    fun failureTimestamp(
        seriesKey: String,
        device: String,
    ): Long? =
        store.getString(failureKey(seriesKey, device))?.substringBefore(BENCHMARK_FIELD_SEPARATOR)
            ?.toLongOrNull()?.takeIf { it >= 0L }

    fun failureTest(
        seriesKey: String,
        device: String,
    ): BenchmarkTestContext? =
        store.getString(failureKey(seriesKey, device))?.let {
            decodeTest(it.substringAfter(BENCHMARK_FIELD_SEPARATOR, ""))
        }

    fun currentMeasurement(
        seriesKey: String,
        device: String,
    ): BenchmarkRecord? = outcome(seriesKey, device).current

    private fun failureKey(
        seriesKey: String,
        device: String,
    ) = "benchmark_failure.$seriesKey|$device"

    /** The saved samples for [engineId] on [device], oldest first; empty when nothing valid is stored. */
    fun history(
        engineId: String,
        device: String,
    ): List<BenchmarkRecord> {
        val raw = store.getString(key(engineId, device)) ?: return emptyList()
        return raw.split(RECORD_SEPARATOR)
            .mapNotNull { line -> decode(engineId, device, line) }
            .sortedBy { it.timestampMillis }
    }

    /**
     * Every indexed (series, device) with saved samples or a failure. The index is maintained by
     * [record], [recordFailure], [replaceHistory], and [clear]
     * so a caller that doesn't already know which engine+device pairs to ask about - e.g. a full
     * backup export (issue #149) - can enumerate every saved history without [PreferenceStore]
     * gaining Android-style key-listing.
     */
    fun allKeys(): List<Pair<String, String>> =
        store.getStringSet(INDEX_KEY).mapNotNull { entry ->
            val parts = entry.split(BENCHMARK_FIELD_SEPARATOR)
            if (parts.size != FIELD_COUNT) return@mapNotNull null
            parts[0] to parts[1]
        }

    /**
     * Wholesale-replaces the saved history for [engineId] on [device] with [records] (only entries
     * that actually match [engineId]/[device] are kept), sorted oldest-first and trimmed to the most
     * recent [MAX_SAMPLES] - the same invariant [record] maintains one append at a time. Used by
     * backup restore (issue #149), where a whole saved history is written back at once rather than
     * incrementally measured. An empty [records] removes successful samples and preserves any
     * failure. [clear] removes the whole series.
     */
    @Synchronized
    fun replaceHistory(
        engineId: String,
        device: String,
        records: List<BenchmarkRecord>,
    ) {
        val matching = records.filter { it.engineId == engineId && it.device == device }
        if (matching.isEmpty()) {
            store.remove(key(engineId, device))
            if (failureTimestamp(engineId, device) == null) removeFromIndex(engineId, device)
            changes.update { it + 1 }
            return
        }
        val kept = matching.sortedBy { it.timestampMillis }.takeLast(MAX_SAMPLES)
        val serialized = kept.joinToString(RECORD_SEPARATOR, transform = ::encode)
        store.putString(key(engineId, device), serialized)
        addToIndex(engineId, device)
        changes.update { it + 1 }
    }

    /** Forgets the saved history for [engineId] on [device]. A no-op if none was recorded. */
    @Synchronized
    fun clear(
        engineId: String,
        device: String,
    ) {
        store.remove(key(engineId, device))
        store.remove(failureKey(engineId, device))
        removeFromIndex(engineId, device)
        changes.update { it + 1 }
    }

    private fun removeFromIndex(
        engineId: String,
        device: String,
    ) {
        store.putStringSet(INDEX_KEY, store.getStringSet(INDEX_KEY) - indexEntry(engineId, device))
    }

    private fun addToIndex(
        engineId: String,
        device: String,
    ) {
        val existing = allKeys().map { (e, d) -> indexEntry(e, d) }.toSet()
        store.putStringSet(INDEX_KEY, existing + indexEntry(engineId, device))
    }

    private fun encode(record: BenchmarkRecord): String =
        encodeAttempt("${record.timestampMillis}$BENCHMARK_FIELD_SEPARATOR${record.realTimeFactor}", record.test)

    private fun decode(
        engineId: String,
        device: String,
        line: String,
    ): BenchmarkRecord? {
        val parts = line.split(BENCHMARK_FIELD_SEPARATOR, limit = 3)
        if (parts.size < FIELD_COUNT) return null
        val timestamp = parts[0].toLongOrNull() ?: return null
        val rtf = parts[1].toDoubleOrNull() ?: return null
        if (timestamp < 0L || !rtf.isFinite() || rtf < 0.0) return null
        val test = parts.getOrNull(2)?.let { decodeTest(it) ?: return null }
        return BenchmarkRecord(engineId, device, timestamp, rtf, test)
    }

    private fun key(
        engineId: String,
        device: String,
    ) = "$KEY_PREFIX$engineId$BENCHMARK_FIELD_SEPARATOR$device"

    private fun indexEntry(
        engineId: String,
        device: String,
    ) = "$engineId$BENCHMARK_FIELD_SEPARATOR$device"

    companion object {
        private const val KEY_PREFIX = "benchmark_history."
        private const val RECORD_SEPARATOR = "\n"
        private const val FIELD_COUNT = 2
        private const val MAX_SAMPLES = 50

        // Index of every "engineId|device" pair ever recorded, so allKeys() can enumerate without
        // PreferenceStore exposing key-listing.
        private const val INDEX_KEY = "benchmark_history_index"
    }
}

private const val BENCHMARK_FIELD_SEPARATOR = "|"

private fun encodeAttempt(
    values: String,
    test: BenchmarkTestContext?,
): String = if (test == null) values else values + BENCHMARK_FIELD_SEPARATOR + Json.encodeToString(test)

private fun decodeTest(raw: String): BenchmarkTestContext? =
    runCatching { Json.decodeFromString<BenchmarkTestContext>(raw) }.getOrNull()
