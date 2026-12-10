package com.phonetts.app.diagnostics

import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.diagnostics.FailureExplainer
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.ErrorLogEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

internal fun DurableErrorLog.recordFailure(
    source: String,
    error: Throwable,
    context: FailureContext,
    subject: String? = null,
    operationId: String? = null,
): String {
    if (error is CancellationException) throw error
    val message = FailureExplainer.explain(error, context)
    record(ErrorLogEntry(System.currentTimeMillis(), source, message, subject, operationId, error.stackTraceToString()))
    return message
}


internal suspend fun DurableErrorLog.persistFailure(
    source: String,
    error: Throwable,
    context: FailureContext,
    subject: String? = null,
    operationId: String? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): String = withContext(dispatcher) { recordFailure(source, error, context, subject, operationId) }
