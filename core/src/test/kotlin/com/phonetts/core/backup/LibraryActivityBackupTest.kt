package com.phonetts.core.backup

import com.phonetts.core.prefs.LibrarySort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LibraryActivityBackupTest {
    @Test
    fun readingActivityAndDatesSurvivePortableRestore() {
        val source = freshStores()
        source.library.add("older", "Older text.", 1, modifiedAtMillis = 3)
        source.library.add("newer", "Newer text.", 2)
        source.library.markRead("older", 5)
        source.library.markRead("older", 4)
        val restored = freshStores()

        BackupRestorer.restore(BackupExporter.export(source, nowMillis = 6), restored, RestoreMode.MERGE)

        assertEquals(listOf("newer", "older"), restored.library.list().map { it.id })
        assertEquals(listOf("older", "newer"), restored.library.list(LibrarySort.LAST_READ).map { it.id })
        assertEquals(1L, restored.library.get("older")?.savedAtMillis)
        assertEquals(3L, restored.library.get("older")?.modifiedAtMillis)
        assertEquals(5L, restored.library.get("older")?.lastReadAtMillis)
        assertNull(restored.library.get("newer")?.lastReadAtMillis)
    }
}
