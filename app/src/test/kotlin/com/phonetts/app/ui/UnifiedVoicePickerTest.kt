package com.phonetts.app.ui

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.ui.theme.PhoneTtsTheme
import com.phonetts.core.engine.Voice
import com.phonetts.core.testing.testDescriptor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class UnifiedVoicePickerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun voiceSearchRemainsOpenWhenImeInsetsHideTheVoiceRow() {
        val graph = ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph
        val model = testDescriptor("picker", "fixture", voices = listOf(Voice("a", "Anna", "en"), Voice("b", "Bea", "en")))
        graph.catalog.add(model)
        val store = ViewModelStore()
        val vm = TtsViewModel(graph)
        store.put("reader", vm)
        vm.selectModel(model)
        try {
            compose.setContent { PhoneTtsTheme { TtsScreen(vm, {}) } }

            compose.onNodeWithText("Anna").performClick()
            val search = compose.onNodeWithText("Search voices")
            search.performClick().assertIsFocused().performTextInput("Be")
            compose.runOnIdle {
                val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
                val ime = WindowInsetsCompat.Type.ime()
                val insets = WindowInsetsCompat.Builder()
                    .setInsets(ime, Insets.of(0, 0, 0, 280))
                    .setVisible(ime, true)
                    .build()
                ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), insets)
            }

            compose.onNodeWithContentDescription("Open navigation menu").assertDoesNotExist()
            compose.onNodeWithText("Be").assertIsFocused()
            compose.onNodeWithText("Anna").assertDoesNotExist()
            compose.onNodeWithText("Bea").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle { assertEquals("b", vm.state.value.voiceId) }
            compose.onNodeWithText("Search voices").assertDoesNotExist()
        } finally {
            store.clear()
        }
    }
}
