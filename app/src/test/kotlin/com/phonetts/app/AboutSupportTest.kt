package com.phonetts.app

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phonetts.app.support.AboutSupport
import com.phonetts.app.testing.createRobolectricComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AboutSupportTest {
    @get:Rule
    val compose = createRobolectricComposeRule()

    private val destinations = mutableListOf<String>()

    @Test
    fun bugReportReceivesDiagnosticsOnlyAfterUserPreviewsThem() {
        render()
        compose.onNodeWithText("Report a bug").performClick()
        compose.onNodeWithText("Open GitHub draft").performClick()
        compose.runOnIdle {
            val body = Uri.parse(destinations.last()).getQueryParameter("body").orEmpty()
            assertFalse(body.contains("Available memory"))
        }

        compose.onNodeWithText("Report a bug").performClick()
        compose.onNodeWithText("Preview optional diagnostics").performClick()
        compose.onNodeWithText("Opening the draft sends the fields above to GitHub.").assertIsDisplayed()
        compose.onNodeWithText("Open GitHub draft").performClick()
        compose.runOnIdle {
            val body = Uri.parse(destinations.last()).getQueryParameter("body").orEmpty()
            assertTrue(body.contains("PhoneTTS 1.2.3"))
            assertTrue(body.contains("Available memory"))
        }
    }

    @Test
    fun whatsNewCanOpenTheBundledReleaseHistory() {
        render()
        compose.onNodeWithText("What's New").performClick()
        compose.onNodeWithText("Release history").performClick()
        compose.onNodeWithText("PhoneTTS changelog", substring = true).assertExists()
    }

    private fun render() {
        val fakeBrowser = object : UriHandler {
            override fun openUri(uri: String) {
                destinations += uri
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides fakeBrowser) {
                MaterialTheme { Column { AboutSupport("1.2.3", "https://github.com/example/PhoneTTS", null) } }
            }
        }
    }
}
