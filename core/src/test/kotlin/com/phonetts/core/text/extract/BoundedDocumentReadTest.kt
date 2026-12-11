package com.phonetts.core.text.extract

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class BoundedDocumentReadTest {
    @Test
    fun acceptsInputAtTheLimitAndRejectsLargerInput() {
        val bytes = byteArrayOf(1, 2, 3)
        assertContentEquals(bytes, BoundedDocumentRead.read(bytes.inputStream(), 3))
        assertFailsWith<IllegalArgumentException> { BoundedDocumentRead.read(bytes.inputStream(), 2) }
    }
}
