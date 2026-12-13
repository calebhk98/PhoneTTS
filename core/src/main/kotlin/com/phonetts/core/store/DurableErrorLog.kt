package com.phonetts.core.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** A copyable error with an optional subject, operation ID, and full technical detail. */
@Serializable
data class ErrorLogEntry(
    val atMs: Long,
    val source: String,
    val message: String,
    val subject: String? = null,
    val operationId: String? = null,
    val detail: String? = null,
    val isFailure: Boolean = true,
    val category: String? = null,
) {
    fun formatted(): String {
        val summary = listOfNotNull(subject, message).joinToString(": ")
        return summary + detail?.let { "\n$it" }.orEmpty()
    }
}

/** App-wide, bounded, newest-first log persisted through the app's durable store. */
class DurableErrorLog(
    store: DurableStore,
    documentName: String = DOCUMENT_NAME,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val backing = JsonListStore(store, documentName, ErrorLogEntry.serializer(), maxEntries)
    private val retained = MutableStateFlow(backing.all())
    val changes = retained.asStateFlow()

    @Synchronized
    fun record(entry: ErrorLogEntry) {
        replace((listOf(entry) + retained.value).take(maxEntries))
    }

    fun record(
        atMs: Long,
        source: String,
        message: String,
    ) {
        record(ErrorLogEntry(atMs, source, message))
    }

    fun entries(): List<ErrorLogEntry> = retained.value

    @Synchronized
    fun merge(entries: List<ErrorLogEntry>): Boolean {
        val merged = (retained.value + entries).distinct().sortedByDescending { it.atMs }.take(maxEntries)
        replace(merged)
        return backing.all() == merged
    }

    @Synchronized
    fun clear(source: String? = null) {
        replace(retained.value.filter { source != null && it.source != source })
    }

    @Synchronized
    fun clearFailures() {
        replace(retained.value.filterNot { it.isFailure })
    }

    private fun replace(entries: List<ErrorLogEntry>) {
        backing.replaceAll(entries)
        retained.value = entries
    }

    companion object {
        const val DOCUMENT_NAME = "error_log"
        const val DEFAULT_MAX_ENTRIES = 100
    }
}
