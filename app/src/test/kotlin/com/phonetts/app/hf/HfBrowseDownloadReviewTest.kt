package com.phonetts.app.hf

import androidx.lifecycle.ViewModelStore
import com.phonetts.app.testing.FakeHttpClient
import com.phonetts.core.download.hf.HfCatalog
import com.phonetts.core.download.hf.HfModelSummary
import com.phonetts.core.download.hf.HfSizeEstimator
import com.phonetts.core.download.hf.RunCompatibility
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.resolver.InMemoryOverrideStore
import com.phonetts.core.resolver.Resolver
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.sideload.ModelImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HfBrowseDownloadReviewTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun oversizedAppleBundleRemainsDownloadOnlyAndCannotStart() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val store = ViewModelStore()
        try {
            val repo = "mlx-community/fixture"
            val catalog = ModelCatalog()
            val importer = ModelImporter(
                DirectoryBundleReader(),
                Resolver(emptyList(), InMemoryOverrideStore()) { it.id },
                catalog,
            )
            val hf = HfCatalog(FakeHttpClient { url ->
                if ("/tree/" in url) {
                    """[{"type":"file","path":"model.safetensors","size":828500000000},{"type":"file","path":"README.md","size":1000}]"""
                } else {
                    "[]"
                }
            })
            val downloader = HfDownloader(files.newFolder(), importer, freeBytes = { 1_000_000_000L })
            val viewModel = HfBrowseViewModel(hf, downloader, catalog)
            store.put("browse", viewModel)
            viewModel.download(HfModelSummary(repo))
            val state = withTimeout(5_000) { viewModel.state.first { it.downloadReview != null } }
            val review = requireNotNull(state.downloadReview)
            assertEquals(RunCompatibility.IMPOSSIBLE, review.compatibility)
            assertEquals(828_500_000_000L, HfSizeEstimator.estimateItems(review.items).knownBytes)
            assertTrue(review.freeStorageExceeded)
            viewModel.confirmDownload()
            assertTrue(viewModel.state.value.downloads.isEmpty())

            catalog.markUnresolved(com.phonetts.app.ModelStorage.sanitize(repo), "No matching engine")
            assertEquals(LocalModelStatus.ENGINE_REQUIRED, viewModel.localStatus(repo))
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
