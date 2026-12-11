package com.phonetts.app.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.DurableStore
import com.phonetts.core.store.ErrorLogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID

internal fun traceSpeech(event: String) {
    Log.d("PhoneTTS-Speech", "t=${SystemClock.elapsedRealtimeNanos()} $event")
}

internal fun nativeMemory(): String =
    "nativeHeapBytes=${Debug.getNativeHeapAllocatedSize()} " +
        runCatching {
            java.io.File("/proc/self/status").useLines { lines ->
                lines.filter { it.startsWith("VmRSS:") || it.startsWith("VmHWM:") }.joinToString(" ")
            }
        }.getOrDefault("")

/** Active operations live in app-private storage and are replaced atomically at each checkpoint. */
class OperationJournal(
    private val context: Context,
    private val store: DurableStore,
    private val errors: DurableErrorLog,
) {
    private val active = JSONObject()
    private var recovered = false
    private val interruptedCount = MutableStateFlow(0)
    val interruptions = interruptedCount.asStateFlow()

    @Synchronized
    fun begin(source: String, subject: String, detail: String): Entry {
        recover()
        val entry = Entry(UUID.randomUUID().toString())
        active.put(entry.id, JSONObject().apply {
            put("source", source)
            put("subject", subject)
            put("pid", Process.myPid())
            put("startedAtMs", System.currentTimeMillis())
            put("lastCheckpoint", detail)
        })
        save()
        return entry
    }

    @Synchronized
    fun recover() {
        if (recovered) return
        recovered = true
        val saved = store.read(DOCUMENT) ?: return
        val previous = runCatching { JSONObject(saved) }.getOrNull() ?: return
        val exits = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) recentExits() else emptyList()
        val entries = previous.keys().asSequence().mapNotNull { id ->
            val record = previous.optJSONObject(id) ?: return@mapNotNull null
            val started = record.optLong("startedAtMs")
            val exit = exits.firstOrNull { it.pid == record.optInt("pid") && it.atMs >= started }
            ErrorLogEntry(
                started, INTERRUPTION_SOURCE, "${record.optString("source")} was interrupted",
                record.optString("subject"), id,
                "${record.optString("lastCheckpoint")}\n${exit?.detail ?: "No matching Android exit record was available"}",
                isFailure = exit?.failure == true,
            )
        }.toList()
        if (entries.isEmpty()) return
        interruptedCount.value = entries.size
        if (errors.merge(entries)) store.delete(DOCUMENT)
    }

    private fun save() = store.write(DOCUMENT, active.toString())

    inner class Entry(val id: String) : AutoCloseable {
        fun checkpoint(detail: String) = synchronized(this@OperationJournal) {
            val record = active.optJSONObject(id) ?: return@synchronized
            record.put("lastCheckpoint", "t=${SystemClock.elapsedRealtimeNanos()} $detail")
            save()
        }

        override fun close() = synchronized(this@OperationJournal) {
            active.remove(id)
            save()
        }
    }

    private data class Exit(val pid: Int, val atMs: Long, val detail: String, val failure: Boolean)

    @RequiresApi(Build.VERSION_CODES.R)
    private fun recentExits(): List<Exit> = runCatching {
        context.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(context.packageName, 0, 16).orEmpty().map { exit ->
                val reason = when (exit.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Java crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "user requested"
                    ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
                    ApplicationExitInfo.REASON_SIGNALED -> "signaled"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "self exit"
                    else -> "other"
                }
                val signal = when (exit.status) {
                    6 -> " SIGABRT"
                    9 -> " SIGKILL"
                    11 -> " SIGSEGV"
                    else -> ""
                }.takeIf { exit.reason == ApplicationExitInfo.REASON_SIGNALED }.orEmpty()
                Exit(
                    exit.pid, exit.timestamp,
                    "Android exit=$reason (${exit.reason}) status=${exit.status}$signal atMs=${exit.timestamp} " +
                        "pssKiB=${exit.pss} rssKiB=${exit.rss} description=${exit.description}",
                    exit.reason in setOf(
                        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_ANR,
                    ) || signal in setOf(" SIGABRT", " SIGSEGV"),
                )
            }
    }.getOrElse {
        Log.w("PhoneTTS-Speech", "Could not query Android process exit history", it)
        emptyList()
    }

    companion object {
        const val INTERRUPTION_SOURCE = "interrupted operation"
        private const val DOCUMENT = "active_operations"
    }
}
