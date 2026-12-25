package com.kladde.app.photos

import androidx.compose.material3.Text
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PhotoViewerAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun samplePhoto(): LoadedPhoto.Ready = LoadedPhoto.Ready(ImageBitmap(100, 100))

    @Test
    fun previousAndNextButtonsNavigateAndUpdatePoliteLiveRegion() {
        val photo = samplePhoto()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(
                    count = 3,
                    initialIndex = 0,
                    onClose = {},
                    action = { page -> Text("Action $page") },
                ) { photo }
            }
        }

        val previous = context.getString(R.string.photo_viewer_previous)
        val next = context.getString(R.string.photo_viewer_next)
        val liveRegionMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

        compose.onNode(liveRegionMatcher)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 1, 3)))
        compose.onNodeWithContentDescription(previous).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription(next).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Action 0").assertIsDisplayed()

        compose.onNodeWithContentDescription(next).performClick()
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 2, 3)))
        compose.onNodeWithContentDescription(previous).assertIsEnabled()
        compose.onNodeWithContentDescription(next).assertIsEnabled()

        compose.onNodeWithContentDescription(next).performClick()
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 3, 3)))
        compose.onNodeWithContentDescription(previous).assertIsEnabled()
        compose.onNodeWithContentDescription(next).assertIsNotEnabled()

        compose.onNodeWithContentDescription(previous).performClick()
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 2, 3)))
    }

    @Test
    fun singlePhotoHidesPreviousAndNextButtons() {
        val photo = samplePhoto()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(
                    count = 1,
                    initialIndex = 0,
                    onClose = {},
                ) { photo }
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_previous)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_next)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_zoom_in)).assertIsDisplayed()
    }

    @Test
    fun zoomAndPanButtonsTogglePanControlsAndResetState() {
        val photo = samplePhoto()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(
                    count = 2,
                    initialIndex = 0,
                    onClose = {},
                ) { photo }
            }
        }

        val zoomIn = context.getString(R.string.photo_viewer_zoom_in)
        val zoomOut = context.getString(R.string.photo_viewer_zoom_out)
        val reset = context.getString(R.string.photo_viewer_zoom_reset)
        val panUp = context.getString(R.string.photo_viewer_pan_up)
        val panDown = context.getString(R.string.photo_viewer_pan_down)
        val panLeft = context.getString(R.string.photo_viewer_pan_left)
        val panRight = context.getString(R.string.photo_viewer_pan_right)

        compose.onNodeWithContentDescription(zoomIn).assertIsEnabled()
        compose.onNodeWithContentDescription(zoomOut).assertIsNotEnabled()
        compose.onNodeWithContentDescription(reset).assertIsNotEnabled()
        compose.onNodeWithContentDescription(panUp).assertDoesNotExist()
        compose.onNodeWithContentDescription(panDown).assertDoesNotExist()
        compose.onNodeWithContentDescription(panLeft).assertDoesNotExist()
        compose.onNodeWithContentDescription(panRight).assertDoesNotExist()

        compose.onNodeWithContentDescription(zoomIn).performClick()
        compose.onNodeWithContentDescription(zoomOut).assertIsEnabled()
        compose.onNodeWithContentDescription(reset).assertIsEnabled()
        compose.onNodeWithContentDescription(panUp).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(panDown).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(panLeft).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(panRight).assertIsDisplayed().performClick()

        compose.onNodeWithContentDescription(reset).performClick()
        compose.onNodeWithContentDescription(zoomOut).assertIsNotEnabled()
        compose.onNodeWithContentDescription(reset).assertIsNotEnabled()
        compose.onNodeWithContentDescription(panUp).assertDoesNotExist()
    }

    @Test
    fun keyboardShortcutsNavigatePagesZoomPanAndClose() {
        val photo = samplePhoto()
        var closed = false
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(
                    count = 3,
                    initialIndex = 0,
                    onClose = { closed = true },
                ) { photo }
            }
        }

        val liveRegionMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val panRight = context.getString(R.string.photo_viewer_pan_right)

        // Unzoomed arrow keys switch pages
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 2, 3)))

        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 1, 3)))

        // Equals/Plus zooms in and shows pan controls; arrow keys pan instead of switching pages
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Equals) }
        compose.onNodeWithContentDescription(panRight).assertIsDisplayed()

        compose.onNode(isFocused()).performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionDown)
        }
        compose.onNode(liveRegionMatcher)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.photo_viewer_item_label, 1, 3)))

        // Minus zooms back out; Zero resets zoom
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Plus) }
        compose.onNodeWithContentDescription(panRight).assertIsDisplayed()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Zero) }
        compose.onNodeWithContentDescription(panRight).assertDoesNotExist()

        // Escape closes viewer
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        assertTrue(closed)
    }
}
