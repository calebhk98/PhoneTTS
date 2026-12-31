package com.phonetts.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.phonetts.app.PhoneTtsApplication
import com.phonetts.app.testing.createRobolectricComposeRule
import com.phonetts.core.audio.export.WavEncoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class FollowSpeechTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val store = ViewModelStore()

    @After fun tearDown() = store.clear()

    @Test
    fun wordHighlightMovesWithinSentenceEvenWhenFollowIsOff() {
        val reader = TtsViewModel(ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph)
        store.put("reader", reader)
        val sentence = "One two three."
        val fraction = mutableStateOf(0.0)
        compose.setContent {
            MaterialTheme {
                Column {
                    val state = TtsViewModel.UiState(text = sentence, exportFormat = WavEncoder(), sentenceFraction = fraction.value)
                    DocumentReader(
                        reader, state, listOf(sentence), 0, false, {}, MaterialTheme.typography.bodyLarge, {}, Modifier.weight(1f),
                    )
                }
            }
        }
        fun highlightedWord(): String {
            val text = compose.onNodeWithText(sentence).fetchSemanticsNode().config[SemanticsProperties.Text].single()
            val span = text.spanStyles.last()
            return text.text.substring(span.start, span.end)
        }
        assertEquals("One", highlightedWord())
        compose.runOnIdle { fraction.value = 0.9 }
        assertEquals("three", highlightedWord())
    }

    @Test
    fun followTracksSpeechAndFindJumpsOnceWithoutEnablingFollow() {
        val reader = TtsViewModel(ApplicationProvider.getApplicationContext<PhoneTtsApplication>().graph)
        store.put("reader", reader)
        val sentences = List(100) { "Paragraph number $it." }
        val state = TtsViewModel.UiState(text = sentences.joinToString("\n"), exportFormat = WavEncoder())
        val current = mutableStateOf(0)
        val follow = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.height(240.dp)) {
                    DocumentReader(
                        reader, state, sentences, current.value, follow.value, { follow.value = it },
                        MaterialTheme.typography.bodyLarge, {}, Modifier.weight(1f),
                    )
                }
            }
        }
        val toggle = compose.onNodeWithText("Follow speech")
        toggle.assertIsOn()
        compose.runOnIdle { current.value = 45 }
        compose.onNodeWithText(sentences[45]).assertIsDisplayed()
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOff()
        compose.runOnIdle { current.value = 80 }
        compose.onNodeWithText(sentences[45]).assertIsDisplayed()
        compose.onNodeWithContentDescription("Find current sentence").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(sentences[80]).assertIsDisplayed()
        toggle.assertIsOff()
        compose.runOnIdle { current.value = 12 }
        compose.onNodeWithText(sentences[80]).assertIsDisplayed()
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOn()
        compose.onNodeWithText(sentences[12]).assertIsDisplayed()
    }
}
