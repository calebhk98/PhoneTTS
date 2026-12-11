package com.phonetts.app.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.InMemoryDurableStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OperationJournalTest {
    @Test
    fun reportsTheLastCheckpointOnceWithoutAssumingACrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = InMemoryDurableStore()
        val log = DurableErrorLog(store)
        val old = OperationJournal(context, store, log)
        val interrupted = old.begin("synthesis", "Phonon", "opening")
        interrupted.checkpoint("reading utterance=4 chunks=3")
        old.begin("download", "Qwen", "completed cleanly").close()

        val relaunched = OperationJournal(context, store, log)
        relaunched.recover()
        relaunched.recover()

        assertEquals(1, relaunched.interruptions.value)
        val entry = DurableErrorLog(store).entries().single()
        assertEquals(interrupted.id, entry.operationId)
        assertTrue(entry.detail.orEmpty().contains("utterance=4 chunks=3"))
        assertFalse(entry.isFailure)
        OperationJournal(context, store, log).recover()
        assertEquals(1, log.entries().size)
    }

    @Test
    fun matchesAndroidSignalAndUserStopByProcessAndTimestamp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val history = shadowOf(context.getSystemService(ActivityManager::class.java))
        for ((reason, status, message, failed) in listOf(
            ExitCase(ApplicationExitInfo.REASON_USER_REQUESTED, 0, "user requested", false),
            ExitCase(ApplicationExitInfo.REASON_SIGNALED, 11, "SIGSEGV", true),
        )) {
            val store = InMemoryDurableStore()
            val log = DurableErrorLog(store)
            OperationJournal(context, store, log).begin("synthesis", "Phonon", "reading")
            history.addApplicationExitInfo(
                ApplicationExitInfoBuilder.newBuilder()
                    .setProcessName(context.packageName)
                    .setPid(Process.myPid())
                    .setTimestamp(System.currentTimeMillis() + 1L)
                    .setReason(reason)
                    .setStatus(status)
                    .build(),
            )
            OperationJournal(context, store, log).recover()
            assertTrue(log.entries().single().detail.orEmpty().contains(message))
            assertEquals(failed, log.entries().single().isFailure)
        }
    }

    private data class ExitCase(val reason: Int, val status: Int, val message: String, val failed: Boolean)
}
