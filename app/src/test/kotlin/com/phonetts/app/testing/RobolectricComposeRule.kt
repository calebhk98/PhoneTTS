package com.phonetts.app.testing

import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf

/** Registers Compose's empty test host in Robolectric's package manager, outside the real APK. */
internal fun createRobolectricComposeRule() = AndroidComposeTestRule(RobolectricComposeHost()) { host ->
    lateinit var activity: ComponentActivity
    host.scenarioRule.scenario.onActivity { activity = it }
    activity
}

internal class RobolectricComposeHost : TestRule {
    val scenarioRule = ActivityScenarioRule(ComponentActivity::class.java)

    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val host = ComponentName(context, ComponentActivity::class.java)
                shadowOf(context.packageManager).addActivityIfNotPresent(host)
                scenarioRule.apply(base, description).evaluate()
            }
        }
}
