package com.kladde.app.testing

import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * Centralizes legacy (UnconfinedTestDispatcher-backed) Compose test rule creation and legacy
 * soft-input resize setup for pre-v2 instrumentation tests so individual test files never carry
 * blanket `@Suppress("DEPRECATION")`. Migrate callers to `androidx.compose.ui.test.junit4.v2.*`
 * once verified on an Android 17 emulator.
 */
@Suppress("DEPRECATION")
internal fun legacyComposeRule(): ComposeContentTestRule =
    androidx.compose.ui.test.junit4
        .createComposeRule()

@Suppress("DEPRECATION")
internal inline fun <reified A : ComponentActivity> legacyAndroidComposeRule(): AndroidComposeTestRule<ActivityScenarioRule<A>, A> =
    androidx.compose.ui.test.junit4
        .createAndroidComposeRule()

@Suppress("DEPRECATION")
internal fun legacyEmptyComposeRule(): ComposeTestRule =
    androidx.compose.ui.test.junit4
        .createEmptyComposeRule()

@Suppress("DEPRECATION")
internal fun Window.enableLegacyAdjustResizeForTest() {
    setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}
