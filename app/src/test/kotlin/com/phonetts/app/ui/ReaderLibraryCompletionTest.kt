package com.phonetts.app.ui

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.library.ReadingLibraryScreen
import com.phonetts.app.library.ReadingLibraryViewModel
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.prefs.DocumentPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-mdpi")
class ReaderLibraryCompletionTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test
    fun saveNewTextAndSubsequentEditsWithoutLeavingEditor() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val reader = TtsViewModel(graph)
        val store = ViewModelStore().apply { put("reader", reader) }
        try {
            compose.setContent { PhoneTtsTheme { TtsScreen(reader, {}) } }
            compose.onNodeWithContentDescription("Edit document").performSemanticsAction(SemanticsActions.OnClick)
            val editor = compose.onNodeWithContentDescription("Document text")
            editor.performTextReplacement("First draft")
            compose.onNodeWithContentDescription("Document actions").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Save to library").performSemanticsAction(SemanticsActions.OnClick)
            waitFor { reader.state.value.libraryDocumentId != null }
            val id = requireNotNull(reader.state.value.libraryDocumentId)
            assertEquals("First draft", graph.documentLibrary.get(id)?.text)
            compose.onNodeWithText("Saved to library").assertExists()
            editor.performTextReplacement("Revised draft")
            compose.onNodeWithText("Saved to library").assertDoesNotExist()
            compose.onNodeWithContentDescription("Save changes").performSemanticsAction(SemanticsActions.OnClick)
            waitFor { !reader.state.value.documentModified }
            assertEquals("Revised draft", graph.documentLibrary.get(id)?.text)
            assertEquals(1, graph.documentLibrary.list().size)
            editor.assertExists()
        } finally {
            store.clear()
        }
    }

    @Test
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    fun pasteReplaceSelectionAndClearWithoutChangingClipboardOrLibrary() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val original = graph.documentLibrary.add("book", "First bit.", 1, "Original book")
        val reader = TtsViewModel(graph)
        val store = ViewModelStore().apply { put("reader", reader) }
        lateinit var clipboard: ClipboardManager
        fun click(label: String) = compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        try {
            reader.openDocument(original, false)
            compose.setContent {
                clipboard = LocalClipboardManager.current
                PhoneTtsTheme { TtsScreen(reader, {}) }
            }
            compose.runOnIdle { clipboard.setText(AnnotatedString("New text")) }
            click("Clear")
            click("Cancel")
            assertEquals(original.text, reader.state.value.text)
            click("Clear")
            click("Clear text")
            compose.onNodeWithText("Paste").assertExists()
            assertEquals("", reader.state.value.text)
            assertEquals(original.text, graph.documentLibrary.get(original.id)?.text)
            click("Paste")
            assertEquals("New text", reader.state.value.text)
            compose.onNodeWithContentDescription("Edit document").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithContentDescription("Document text").performTextInputSelection(TextRange(0, 3))
            compose.runOnIdle { clipboard.setText(AnnotatedString("Updated")) }
            compose.onNodeWithContentDescription("Paste").performSemanticsAction(SemanticsActions.OnClick)
            assertEquals("Updated text", reader.state.value.text)
        } finally {
            store.clear()
        }
    }

    @Test
    fun editSavedEntryReopenItAndSaveSeparateCopy() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val original = graph.documentLibrary.add("existing", "First bit. Second bit. Third bit.", 1, "Original book")
        graph.documentLibrary.add("unrelated", "An unrelated document.", 2, "Other book")
        graph.documentBookmarks.add(original.id, "Keep", 2, 1, "keep")
        graph.documentBookmarks.add(original.id, "Removed text", 1, 2, "removed")
        graph.documentMemory.record(DocumentPosition(original.id, "engine", "speaker", 1f, 2))
        val reader = TtsViewModel(graph)
        val library = ReadingLibraryViewModel(graph, original.text)
        val store = ViewModelStore().apply {
            put("reader", reader)
            put("library", library)
        }
        val showLibrary = mutableStateOf(true)
        try {
            compose.setContent {
                PhoneTtsTheme {
                    if (showLibrary.value) {
                        ReadingLibraryScreen(library, onOpen = { doc, resume ->
                            reader.openDocument(doc, resume)
                            showLibrary.value = false
                        })
                    } else TtsScreen(reader, {})
                }
            }
            compose.onNodeWithText("Original book").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Resume").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithContentDescription("Edit document").performSemanticsAction(SemanticsActions.OnClick)
            val updated = "Inserted bit. First bit. Rewritten bit. Third bit."
            compose.onNodeWithContentDescription("Document text").performTextReplacement(updated)
            compose.onNodeWithText("Original book · Modified").assertExists()
            compose.onNodeWithContentDescription("Return to reading").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithContentDescription("Document actions").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Save changes").performSemanticsAction(SemanticsActions.OnClick)
            waitFor { graph.documentLibrary.get(original.id)?.text == updated && !reader.state.value.documentModified }
            assertEquals(2, graph.documentLibrary.list().size)
            assertEquals("An unrelated document.", graph.documentLibrary.get("unrelated")!!.text)
            assertEquals(1, graph.documentLibrary.get(original.id)!!.savedAtMillis)
            assertEquals(3, graph.documentMemory.resume(original.id)?.sentenceIndex)
            val bookmarks = graph.documentBookmarks.bookmarksFor(original.id).associateBy { it.id }
            assertEquals(3, bookmarks.getValue("keep").sentenceIndex)
            assertTrue(bookmarks.getValue("removed").needsAdjustment)

            compose.runOnIdle { library.refresh(); showLibrary.value = true }
            compose.onNodeWithText("Resume at chunk", substring = true).performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(original.id, reader.state.value.libraryDocumentId)
            assertEquals(updated, reader.state.value.text)
            compose.onNodeWithContentDescription("Document actions").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Save as new document").performSemanticsAction(SemanticsActions.OnClick)
            waitFor { graph.documentLibrary.list().size == 3 && reader.state.value.libraryDocumentId != original.id }
            assertNotEquals(original.id, reader.state.value.libraryDocumentId)
            assertEquals(updated, graph.documentLibrary.get(reader.state.value.libraryDocumentId!!)!!.text)
            assertEquals(updated, graph.documentLibrary.get(original.id)!!.text)
        } finally {
            store.clear()
        }
    }

    private fun waitFor(done: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }
}
