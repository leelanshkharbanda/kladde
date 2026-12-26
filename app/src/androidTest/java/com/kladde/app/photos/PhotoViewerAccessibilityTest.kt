package com.kladde.app.photos

import android.content.res.Configuration
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PhotoViewerAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun enterKeyboardInputMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After
    fun resetInputMode() {
        InstrumentationRegistry.getInstrumentation().resetInTouchMode()
    }

    private fun enterKeyboardModeAndWait() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.waitForIdle()
    }

    private fun samplePhoto(): LoadedPhoto.Ready = LoadedPhoto.Ready(ImageBitmap(100, 100))

    private fun assertPositionSemantics(
        page: Int,
        count: Int,
    ) {
        val spoken = context.getString(R.string.photo_viewer_item_label, page, count)
        val visible = context.getString(R.string.photo_viewer_position, page, count)
        val liveRegionMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

        val announcement = compose.onNode(liveRegionMatcher)
        announcement.assertIsDisplayed().assertTextEquals(spoken)
        val announcementConfig = announcement.fetchSemanticsNode().config
        assertNull(
            "Counter announcement must not duplicate via stateDescription",
            announcementConfig.getOrNull(SemanticsProperties.StateDescription),
        )
        assertNull(
            "Counter announcement must not duplicate ZoomablePhoto's contentDescription",
            announcementConfig.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(
            "Counter announcement must remain visible to accessibility services",
            announcementConfig.getOrNull(SemanticsProperties.HideFromAccessibility),
        )

        val visibleNodes = compose.onAllNodesWithText(visible).fetchSemanticsNodes()
        assertEquals("Visible counter '$visible' must remain uniquely discoverable", 1, visibleNodes.size)
        val visibleConfig =
            compose
                .onNodeWithText(visible)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config
        assertNotNull(
            "Visible counter must be hidden from TalkBack to avoid duplicate or slash-spoken announcements",
            visibleConfig.getOrNull(SemanticsProperties.HideFromAccessibility),
        )
        assertNull(
            "Visible counter must not declare its own liveRegion",
            visibleConfig.getOrNull(SemanticsProperties.LiveRegion),
        )

        // Photo viewport retains unique contentDescription matcher for existing evidence tests.
        compose.onNodeWithContentDescription(spoken).assertIsDisplayed()
    }

    @Test
    fun previousAndNextButtonsNavigateAndUpdatePoliteLiveRegionWithoutDuplicateAnnouncements() {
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

        assertPositionSemantics(page = 1, count = 3)
        compose.onNodeWithContentDescription(previous).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription(next).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Action 0").assertIsDisplayed()

        compose.onNodeWithContentDescription(next).performClick()
        assertPositionSemantics(page = 2, count = 3)
        compose.onNodeWithContentDescription(previous).assertIsEnabled()
        compose.onNodeWithContentDescription(next).assertIsEnabled()

        compose.onNodeWithContentDescription(next).performClick()
        assertPositionSemantics(page = 3, count = 3)
        compose.onNodeWithContentDescription(previous).assertIsEnabled()
        compose.onNodeWithContentDescription(next).assertIsNotEnabled()

        compose.onNodeWithContentDescription(previous).performClick()
        assertPositionSemantics(page = 2, count = 3)
    }

    @Test
    fun localizedPositionAnnouncementsAreDistinctFromVisibleSlashCounter() {
        listOf(Locale.ENGLISH, Locale.GERMAN, Locale.forLanguageTag("es")).forEach { locale ->
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(config)
            val spoken = localized.getString(R.string.photo_viewer_item_label, 2, 3)
            val visible = localized.getString(R.string.photo_viewer_position, 2, 3)
            assertNotEquals("Locale $locale must announce intelligible text rather than '$visible'", visible, spoken)
            assertFalse("Locale $locale announcement '$spoken' must not contain '/'", spoken.contains('/'))
            assertTrue("Locale $locale announcement '$spoken' must include current index", spoken.contains("2"))
            assertTrue("Locale $locale announcement '$spoken' must include total count", spoken.contains("3"))
        }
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

        val panRight = context.getString(R.string.photo_viewer_pan_right)

        // Unzoomed arrow keys switch pages while the photo surface has focus
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        assertPositionSemantics(page = 2, count = 3)

        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        assertPositionSemantics(page = 1, count = 3)

        // Equals/Plus zooms in and shows pan controls; arrow keys pan instead of switching pages
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Equals) }
        compose.onNodeWithContentDescription(panRight).assertIsDisplayed()

        compose.onNode(isFocused()).performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionDown)
        }
        assertPositionSemantics(page = 1, count = 3)

        // Plus zooms further; Zero resets zoom and returns focus to the viewport
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Plus) }
        compose.onNodeWithContentDescription(panRight).assertIsDisplayed()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Zero) }
        compose.onNodeWithContentDescription(panRight).assertDoesNotExist()

        // Escape closes viewer
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        assertTrue(closed)
    }

    @Test
    fun zoomedViewportDpadPansToClampedBoundaryThenEscapesToEnabledControlWithoutChangingPage() {
        val photo = samplePhoto()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PhotoViewerSurface(
                    count = 3,
                    initialIndex = 0,
                    onClose = {},
                ) { photo }
            }
        }

        val previous = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_previous))
        val next = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_next))
        val close = compose.onNodeWithText(context.getString(R.string.action_close))
        val panLeftLabel = context.getString(R.string.photo_viewer_pan_left)
        val panDownLabel = context.getString(R.string.photo_viewer_pan_down)
        val viewportNodeId = compose.onNode(isFocused()).fetchSemanticsNode().id

        fun viewportHasFocus(): Boolean =
            compose
                .onAllNodes(isFocused())
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.id == viewportNodeId

        fun zoomToMaxFromViewport() {
            compose.onNode(isFocused()).performKeyInput {
                repeat(6) { pressKey(Key.Equals) }
            }
            assertTrue("Viewport must remain focused while zooming via keyboard", viewportHasFocus())
        }

        fun panToEdgeAndEscape(key: Key): Int {
            var presses = 0
            while (viewportHasFocus() && presses < 16) {
                compose.onNode(isFocused()).performKeyInput { pressKey(key) }
                presses++
            }
            assertFalse("D-pad $key must escape the viewport once clamped", viewportHasFocus())
            assertTrue("Expected at least one pan before boundary escape for $key, got $presses", presses >= 2)
            assertPositionSemantics(page = 1, count = 3)
            return presses
        }

        fun resetToCenteredViewport() {
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.Zero) }
            assertTrue("Resetting zoom must return focus to the viewport", viewportHasFocus())
            zoomToMaxFromViewport()
        }

        // Right edge: pans right while keeping focus on viewport, then escapes to enabled Next without paging.
        zoomToMaxFromViewport()
        panToEdgeAndEscape(Key.DirectionRight)
        next.assertIsEnabled().assertIsFocused()

        // Left edge on page 0 (Previous disabled): skips disabled Previous and escapes to enabled Pan left.
        resetToCenteredViewport()
        panToEdgeAndEscape(Key.DirectionLeft)
        previous
            .assertIsNotEnabled()
            .assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused) or isNotFocused())
        compose.onNodeWithContentDescription(panLeftLabel).assertIsEnabled().assertIsFocused()

        // Top edge: pans up, then escapes to enabled Close.
        resetToCenteredViewport()
        panToEdgeAndEscape(Key.DirectionUp)
        close.assertIsEnabled().assertIsFocused()

        // Bottom edge: pans down, then escapes to enabled Pan down.
        resetToCenteredViewport()
        panToEdgeAndEscape(Key.DirectionDown)
        compose.onNodeWithContentDescription(panDownLabel).assertIsEnabled().assertIsFocused()
    }

    @Test
    fun dpadArrowsDoNotPageWhenFocusedOnButtonsAndEscapeWorksFromButton() {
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

        val zoomIn = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_zoom_in))
        val close = compose.onNodeWithText(context.getString(R.string.action_close))

        zoomIn.requestFocus().assertIsFocused()
        zoomIn.performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
        }
        assertPositionSemantics(page = 1, count = 3)

        close.requestFocus().assertIsFocused()
        close.performKeyInput { pressKey(Key.DirectionRight) }
        assertPositionSemantics(page = 1, count = 3)

        // Zoomed viewer also allows D-pad focus to move off buttons and Escape to close
        zoomIn.performClick()
        enterKeyboardModeAndWait()
        close.requestFocus().assertIsFocused()
        close.performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionRight)
        }
        assertPositionSemantics(page = 1, count = 3)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        assertTrue(closed)
    }

    @Test
    fun zoomOutFromBaseStepReturnsFocusToViewportFromZoomOutOrPanButtons() {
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

        val viewportNodeId = compose.onNode(isFocused()).fetchSemanticsNode().id
        val zoomIn = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_zoom_in))
        val zoomOut = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_zoom_out))
        val panRight = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_pan_right))

        fun assertViewportFocused() {
            assertEquals(
                viewportNodeId,
                compose
                    .onAllNodes(isFocused())
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.id,
            )
        }

        // Case 1: focus on Zoom out button at 1.5x, click Zoom out -> 1x returns focus to viewport.
        zoomIn.performClick()
        enterKeyboardModeAndWait()
        zoomOut
            .assertIsEnabled()
            .requestFocus()
            .assertIsFocused()
            .performClick()
        zoomOut.assertIsNotEnabled()
        panRight.assertDoesNotExist()
        assertViewportFocused()

        // Case 2: focus on Pan right button at 1.5x, press '-' -> 1x removes pan button and returns focus to viewport.
        zoomIn.performClick()
        enterKeyboardModeAndWait()
        panRight.assertIsDisplayed().requestFocus().assertIsFocused().performKeyInput {
            pressKey(Key.Minus)
        }
        zoomOut.assertIsNotEnabled()
        panRight.assertDoesNotExist()
        assertViewportFocused()
    }
}
