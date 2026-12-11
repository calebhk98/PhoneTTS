package com.phonetts.core.download.hf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HfModelLicenseTest {
    @Test
    fun parsesHubLicenseAndGatingMetadata() {
        val info =
            catalog(
                """{"id":"publisher/model","gated":"manual","author":"creator","tags":["license:other"],
                "cardData":{"license":"cc-by-nc-nd-4.0","license_link":"LICENSE.md"}}""",
            ).modelInfo("publisher/model")

        assertEquals("creator", info.publisher)
        assertEquals("cc-by-nc-nd-4.0", info.licenseId)
        assertEquals("https://huggingface.co/publisher/model/blob/main/LICENSE.md", info.licenseLink)
        assertEquals(2, info.knownRestrictions.size)
        assertTrue(info.requiresAccess)
    }

    @Test
    fun retainsUnknownLicenseAndDoesNotOfferAnUnsafeLink() {
        val info =
            catalog(
                """{"id":"publisher/model","gated":false,"cardData":{"license_link":"javascript:example"}}""",
            ).modelInfo("publisher/model")
        assertEquals("publisher", info.publisher)
        assertNull(info.licenseId)
        assertNull(info.licenseLink)
        assertTrue(info.knownRestrictions.isEmpty())
        assertFalse(info.requiresAccess)
    }

    private fun catalog(response: String) =
        HfCatalog(
            object : HttpClient {
                override fun getText(
                    url: String,
                    headers: Map<String, String>,
                ): String {
                    assertEquals("https://huggingface.co/api/models/publisher/model", url)
                    return response
                }
            },
        )
}
