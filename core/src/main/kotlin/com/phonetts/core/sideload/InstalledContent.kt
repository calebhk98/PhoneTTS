package com.phonetts.core.sideload

import com.phonetts.core.metrics.ModelBenchmark
import com.phonetts.core.metrics.digestHex
import com.phonetts.core.model.ModelBundle
import com.phonetts.core.prefs.PreferenceStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A metadata cache is an optimization. Explicit verification always reads the selected bundle. */
class InstalledContent(
    private val store: PreferenceStore? = null,
    private val fileChangeToken: (File) -> String = { "" },
) {
    fun fingerprint(
        bundle: ModelBundle,
        verify: Boolean,
        checkActive: () -> Unit = {},
    ): String? {
        val root = bundle.rootPath?.let(::File) ?: return null
        val files = bundle.fileNames.sorted().map { it to root.resolve(it) }

        fun stamp() =
            ModelBenchmark.digest(
                files.flatMap { (name, file) ->
                    listOf(name, file.length().toString(), file.lastModified().toString(), fileChangeToken(file))
                },
            )
        val before = stamp()
        val key = "installed_content." + ModelBenchmark.digest(listOf(root.absolutePath))
        if (!verify) {
            return store?.getString(key)?.takeIf { it.substringBefore(':') == before }?.substringAfter(':')
        }
        val buffer = ByteArray(DIGEST_BUFFER_BYTES)
        val fields =
            files.flatMap { (name, file) ->
                val hash = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { stream ->
                    while (true) {
                        checkActive()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        hash.update(buffer, 0, count)
                    }
                }
                listOf(name, hash.digest().digestHex())
            }
        if (before != stamp()) throw IOException("Model files changed during verification")
        val digest = "sha256-" + ModelBenchmark.digest(fields)
        store?.putString(key, "$before:$digest")
        return digest
    }
}

private const val DIGEST_BUFFER_BYTES = 128 * 1024
