package com.kladde.app.photos

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoImportFeedbackTest {
    @Suppress("DEPRECATION")
    @get:Rule val compose = createComposeRule()

    @Test
    fun announcesActualFailedOrdinalsAndDistinguishesPartialFromNone() {
        val someAttached = mutableStateOf(true)
        val visible = mutableStateOf(true)
        val synthetic = mapOf(2 to PhotoRejection.TOO_LARGE, 4 to PhotoRejection.SOURCE_UNAVAILABLE)
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                if (visible.value) PhotoImportFeedback(synthetic, someAttached.value) { visible.value = false }
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val partial = context.getString(R.string.photo_import_partial)
        val none = context.getString(R.string.photo_import_none)
        val failedSecond = context.getString(R.string.photo_import_too_large, 2)
        val failedFourth = context.getString(R.string.photo_import_source_unavailable, 4)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
        compose.onNodeWithText(partial).assertIsDisplayed()
        compose.onNodeWithText(failedSecond).assertIsDisplayed()
        compose.onNodeWithText(failedFourth).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.photo_import_too_large, 1)).assertDoesNotExist()
        compose.onNodeWithText(
            context.getString(R.string.photo_import_retry_hint, context.getString(R.string.composer_library)),
        ).assertIsDisplayed()

        compose.runOnIdle { someAttached.value = false }
        compose.onNodeWithText(none).assertIsDisplayed()
        compose.onNodeWithText(partial).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.composer_dismiss)).performClick()
        compose.onNodeWithText(failedSecond).assertDoesNotExist()
    }
}
