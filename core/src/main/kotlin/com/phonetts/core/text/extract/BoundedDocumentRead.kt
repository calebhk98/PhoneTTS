package com.phonetts.core.text.extract

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Bounds both ordinary content reads and decompressed document entries when a size is unknown. */
object BoundedDocumentRead {
    const val DEFAULT_LIMIT_BYTES = 32 * 1024 * 1024

    fun read(
        input: InputStream,
        limitBytes: Int = DEFAULT_LIMIT_BYTES,
    ): ByteArray {
        require(limitBytes >= 0)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = input.read(buffer)
        while (count != -1) {
            require(count <= limitBytes - output.size()) { "Document exceeds the supported import size." }
            output.write(buffer, 0, count)
            count = input.read(buffer)
        }
        return output.toByteArray()
    }
}
