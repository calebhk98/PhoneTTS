package com.phonetts.app.automation

import com.phonetts.core.metrics.SynthesisOperation
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.phonetts.app.diagnostics.persistFailure
import com.phonetts.app.AppGraph
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.core.audio.requireSpeechPcm
import com.phonetts.core.audio.export.AudioEncoder
import com.phonetts.core.diagnostics.FailureContext
import com.phonetts.core.automation.AutomationPlanner
import com.phonetts.core.automation.AutomationRequest
import com.phonetts.core.automation.AutomationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent as AndroidIntent

/**
 * The Tasker/`adb`/MacroDroid automation entry point (issue #41). A headless, exported activity:
 * it takes an intent with the documented [AutomationIntent] extras, drives the EXISTING
 * `synthesize()` flow to the caller's file, and returns a result intent - it is simply a THIRD
 * consumer of the one generation path (spec §6.1), alongside playback and file export. It adds NO
 * synthesis logic: it reuses [AppGraph]'s `engineManager` + the shared [AudioEncoder]s untouched.
 *
 * Everything the caller supplied is parsed once into a single [AutomationRequest] and threaded
 * through as that object (owner's request on the issue). All inference runs off the main thread on
 * [Dispatchers.IO]. Fail-closed: bad input or a synthesis error returns RESULT_CANCELED with a
 * reason, never a crash or a half-written guess.
 */
class TtsAutomationActivity : ComponentActivity() {
    // No UI: this activity exists only to run one synthesis job and report the result.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (application as PhoneTtsApplication).graph
        if (!graph.externalAutomationEnabled()) {
            report(Outcome(false, null, "Enable external synthesis in PhoneTTS Settings first."))
            return
        }
        val request = runCatching { AutomationIntent.parse(intent) }.getOrNull()
        if (request == null || intent.action != AutomationIntent.ACTION) {
            report(Outcome(false, null, "Invalid PhoneTTS synthesis request."))
            return
        }
        val output = grantedOutput(request)
        if (output == null) {
            report(Outcome(false, null, "Supply a content URI and grant temporary write access to that URI."))
            return
        }
        lifecycleScope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { synthesizeToFile(graph, request, output) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = graph.durableErrorLog.persistFailure("automation", failure, FailureContext.EXPORTING)
                Outcome(false, null, message)
            }
            report(outcome)
        }
    }

    private fun grantedOutput(request: AutomationRequest): Uri? {
        val uri = request.outputUri?.let(Uri::parse) ?: return null
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || uri.authority == "$packageName.fileprovider") return null
        val write = AndroidIntent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (intent.flags and write == 0) return null
        val clips = intent.clipData
        val included = intent.data == uri || (0 until (clips?.itemCount ?: 0)).any { clips?.getItemAt(it)?.uri == uri }
        if (!included) return null
        return uri.takeIf { checkUriPermission(it, Process.myPid(), Process.myUid(), write) == PackageManager.PERMISSION_GRANTED }
    }

    // Plan the request against the live catalog, then drain the ONE synthesis flow into the caller's
    // URI with the shared encoder. Guard-claused (never-nesting): each failure returns an Outcome.
    private suspend fun synthesizeToFile(
        graph: AppGraph,
        request: AutomationRequest,
        uri: Uri,
    ): Outcome {
        val planned = AutomationPlanner.plan(request, graph.catalog.list())
        if (planned is AutomationResult.Invalid) return Outcome(false, null, planned.reason)
        val plan = (planned as AutomationResult.Planned).plan

        val stream = contentResolver.openOutputStream(uri) ?: error("Cannot open the requested audio output")
        val encoder = encoderFor(graph, uri)

        stream.use { out ->
            encoder.encode(
                graph.engineManager.synthesize(plan.descriptor, plan.voiceId, request.text, plan.params, operation = SynthesisOperation.AUTOMATION).requireSpeechPcm(),
                plan.descriptor.sampleRate,
                out,
            )
        }
        return Outcome(true, request.outputUri, null)
    }

    // Pick the export encoder whose container matches the output file's extension; fall back to the
    // always-available first encoder (WAV). The list + its extensions come from AppGraph.exportFormats
    // (SSOT) - no format string is hardcoded here.
    private fun encoderFor(
        graph: AppGraph,
        uri: Uri,
    ): AudioEncoder {
        val extension = uri.lastPathSegment.orEmpty().substringAfterLast('.', "")
        return graph.exportFormats.firstOrNull { it.format.fileExtension.equals(extension, ignoreCase = true) }
            ?: graph.exportFormats.first()
    }

    private fun report(outcome: Outcome) {
        val data = AndroidIntent().putExtra(AutomationIntent.RESULT_SUCCESS, outcome.success)
        outcome.outputUri?.let { data.putExtra(AutomationIntent.RESULT_OUTPUT_URI, it) }
        outcome.error?.let { data.putExtra(AutomationIntent.RESULT_ERROR, it) }
        setResult(if (outcome.success) RESULT_OK else RESULT_CANCELED, data)
        finish()
    }

    // The single result carried back to the caller - mirrors the RESULT_* extras of the reply intent.
    private data class Outcome(
        val success: Boolean,
        val outputUri: String?,
        val error: String?,
    )
}
