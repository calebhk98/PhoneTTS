package com.phonetts.app.hf

import com.phonetts.app.testing.FakeHttpClient
import com.phonetts.core.download.hf.HfCatalog
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.resolver.InMemoryOverrideStore
import com.phonetts.core.resolver.Resolver
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.sideload.ModelImporter
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.InMemoryDurableStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** Browse failures are available from the same durable log read by Help. */
@OptIn(ExperimentalCoroutinesApi::class)
class HfBrowseErrorLogPersistenceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(durableErrorLog: DurableErrorLog? = null): HfBrowseViewModel {
        val modelCatalog = ModelCatalog()
        val importer =
            ModelImporter(
                DirectoryBundleReader(),
                Resolver(engines = emptyList(), overrideStore = InMemoryOverrideStore()) { bundle -> bundle.id },
                modelCatalog,
            )
        val files = tmp.newFolder("models-${System.nanoTime()}")
        val downloader = if (durableErrorLog == null) HfDownloader(files, importer)
        else HfDownloader(files, importer, errorLog = durableErrorLog)
        val failingHttp = FakeHttpClient { throw IOException("simulated offline search failure") }
        val hfCatalog = HfCatalog(failingHttp)
        return HfBrowseViewModel(
            catalog = hfCatalog,
            downloader = downloader,
            modelCatalog = modelCatalog,
        )
    }

    private fun awaitState(
        viewModel: HfBrowseViewModel,
        timeoutMs: Long = 5_000,
        predicate: (HfBrowseUiState) -> Boolean,
    ): HfBrowseUiState {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = viewModel.state.value
        while (System.currentTimeMillis() < deadline) {
            last = viewModel.state.value
            if (predicate(last)) return last
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for HfBrowseViewModel state; last state: $last")
    }

    @Test
    fun `a search failure is recorded once in the shared durable log`() {
        val durableErrorLog = DurableErrorLog(InMemoryDurableStore())
        // HfBrowseViewModel's own init block already runs one search() as soon as it's constructed
        // (see its `init { runCatching { search() } ... }`) - the failing HTTP client means THAT
        // first attempt is the one that fails, so this test doesn't call search() again itself
        // (which would double the count: two failures logged where the assertion below expects one).
        val viewModel = newViewModel(durableErrorLog)

        val state = awaitState(viewModel) { !it.loading }

        assertTrue("the session error banner must still show (issue #3, unchanged)", state.error != null)
        val entries = durableErrorLog.entries()
        assertEquals("the failure must reach the durable log exactly once", 1, entries.size)
        assertEquals("browse", entries.single().source)
        assertTrue(
            "the durable entry must carry a real, human-readable message, not blank",
            entries.single().message.isNotBlank(),
        )
    }

    @Test
    fun `a downloader using its default store still exposes search failures`() {
        val viewModel = newViewModel()

        val state = awaitState(viewModel) { !it.loading }

        assertTrue(state.error != null)
        assertEquals("browse", viewModel.errors.value.single().source)
    }
}
