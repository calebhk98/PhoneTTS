package com.phonetts.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Repository identity as recorded by the download plan or the engine's pinned manifest. */
@Serializable
data class ModelSource(val repoId: String, val revision: String, val variant: String? = null) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        const val FILE_NAME = ".phonetts-source.json"

        fun decode(text: String?): ModelSource? =
            text?.let { runCatching { Json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}
