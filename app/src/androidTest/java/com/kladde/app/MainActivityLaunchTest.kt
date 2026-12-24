package com.kladde.app

import android.app.ActivityManager
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {
    @Suppress("DEPRECATION")
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun launchesSingleNeutralActivityWithDebugPackageId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.kladde.app.debug", context.packageName)

        // MainActivity immediately clears the launch intent; ActivityScenario matches its filter fields.
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText("Kladde").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Kladde").assertIsDisplayed()

            val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            context.startActivity(launcher)
            composeRule.onNodeWithText("Kladde").assertIsDisplayed()

            val activityManager = checkNotNull(context.getSystemService(ActivityManager::class.java))
            val appTasks = activityManager.appTasks
            assertEquals(1, appTasks.size)
            assertEquals(1, appTasks.single().taskInfo?.numActivities)
        }
    }
}
