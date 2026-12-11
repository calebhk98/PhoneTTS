package com.phonetts.core.download.hf

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI

/** Public model metadata. The Hub's card fields vary between repositories. */
@Serializable
data class HfModelInfo(
    val id: String,
    val sha: String? = null,
    val author: String? = null,
    val tags: List<String> = emptyList(),
    val cardData: JsonObject? = null,
    val gated: JsonElement? = null,
) {
    val publisher: String? get() = author?.takeIf { it.isNotBlank() } ?: id.substringBefore('/', "").ifBlank { null }
    val licenseId: String? get() =
        cardString("license") ?: tags.firstNotNullOfOrNull {
            it.removePrefix("license:").takeIf { license -> it.startsWith("license:") && license.isNotBlank() }
        }
    val licenseName: String? get() = cardString("license_name")
    val requiresAccess: Boolean get() = (gated as? JsonPrimitive)?.contentOrNull?.let { it in GATED_VALUES } == true

    val licenseLink: String? get() =
        cardString("license_link")?.let { link ->
            runCatching {
                val uri = URI(HfEndpoints.modelPageUrl(id) + "/blob/${HfCatalog.DEFAULT_REVISION}/").resolve(link)
                uri.toString().takeIf { uri.scheme == "https" && uri.host != null && uri.userInfo == null }
            }.getOrNull()
        }

    val knownRestrictions: List<String> get() {
        val cc = licenseId?.lowercase().orEmpty()
        if (!cc.startsWith("cc-by-")) return emptyList()
        val terms = cc.split('-').toSet()
        return listOfNotNull(
            "nc".takeIf { it in terms }?.let { "Commercial use is restricted." },
            "nd".takeIf { it in terms }?.let { "Sharing adaptations is restricted." },
            "sa".takeIf { it in terms }?.let { "Shared adaptations must use the applicable share-alike terms." },
        )
    }

    private fun cardString(key: String): String? =
        (cardData?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        private val GATED_VALUES = setOf("true", "auto", "manual")
    }
}
