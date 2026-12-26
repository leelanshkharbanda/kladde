package com.kladde.app.design

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.ProfileEntity
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedClock
import com.kladde.app.feed.FeedDayHeader
import com.kladde.app.feed.FeedDaySummary
import com.kladde.app.reminders.ReminderSchedule
import com.kladde.app.reminders.RemindersScreen
import com.kladde.app.reminders.RemindersScreenState
import com.kladde.app.settings.AppThemeMode
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.LocalSecurityPreferences
import com.kladde.app.settings.OwnerProfileScreen
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class KladdeFocusRingTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun enterKeyboardInputMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After
    fun resetInputMode() {
        InstrumentationRegistry.getInstrumentation().resetInTouchMode()
    }

    @Test
    fun coreButtonsAndRefactoredControlsRenderFocusRingAndKeepClickSemantics() {
        var primaryClicks = 0
        var secondaryClicks = 0
        var pillClicks = 0
        var iconClicks = 0
        var dayClicks = 0

        compose.setContent {
            KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                Column(Modifier.width(320.dp).padding(12.dp)) {
                    KladdePrimaryButton("Primary", onClick = { primaryClicks++ })
                    KladdeSecondaryButton("Secondary", onClick = { secondaryClicks++ })
                    MetadataPill("Tag pill", onClick = { pillClicks++ })
                    FloatingIconButton(onClick = { iconClicks++ }, contentDescription = "Close icon") {
                        DesignGlyph(DesignIcon.Close)
                    }
                    DaySummaryPill(
                        dayLabel = "Today",
                        entryCount = 2,
                        accessibleSummary = "Today summary",
                        onClick = { dayClicks++ },
                    )
                }
            }
        }

        val accent = KladdeLightColors.accent
        val canvas = KladdeLightColors.canvas

        val primary = compose.onNodeWithText("Primary")
        assertFalse("Primary button should not show canvas separator before focus", primary.hasBorderColor(canvas))
        primary.focusInKeyboardMode()
        assertTrue("Primary button missing accent outer focus ring", primary.hasBorderColor(accent))
        assertTrue("Primary button missing canvas inner separator ring", primary.hasBorderColor(canvas))
        primary.performClick()
        assertEquals(1, primaryClicks)

        val secondary = compose.onNodeWithText("Secondary")
        assertFalse("Secondary button should not show accent focus ring before focus", secondary.hasBorderColor(accent))
        secondary.focusInKeyboardMode()
        assertTrue("Secondary button missing accent focus ring", secondary.hasBorderColor(accent))
        secondary.performClick()
        assertEquals(1, secondaryClicks)

        val pill = compose.onNodeWithText("Tag pill")
        assertFalse("MetadataPill should not show accent focus ring before focus", pill.hasBorderColor(accent))
        pill.focusInKeyboardMode()
        assertTrue("MetadataPill missing accent focus ring", pill.hasBorderColor(accent))
        pill.performClick()
        assertEquals(1, pillClicks)

        val icon = compose.onNodeWithContentDescription("Close icon")
        assertFalse("FloatingIconButton should not show accent focus ring before focus", icon.hasBorderColor(accent))
        icon.focusInKeyboardMode()
        assertTrue("FloatingIconButton missing accent focus ring", icon.hasBorderColor(accent))
        icon.performClick()
        assertEquals(1, iconClicks)

        val day = compose.onNodeWithContentDescription("Today summary")
        assertFalse("DaySummaryPill should not show accent focus ring before focus", day.hasBorderColor(accent))
        day.focusInKeyboardMode()
        assertTrue("DaySummaryPill missing accent focus ring", day.hasBorderColor(accent))
        day.performClick()
        assertEquals(1, dayClicks)
    }

    @Test
    fun segmentedToggleAndMoodChoicesRenderFocusRingWithoutBreakingSelection() {
        var selectedSegment by mutableIntStateOf(0)
        var selectedMood by mutableStateOf<Int?>(null)

        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true, preferSolidPanels = true) {
                Column(Modifier.width(320.dp).padding(12.dp)) {
                    KladdeSegmentedGlassToggle(
                        options =
                            listOf(
                                SegmentedOption("Day", selected = selectedSegment == 0) { selectedSegment = 0 },
                                SegmentedOption("Month", selected = selectedSegment == 1) { selectedSegment = 1 },
                            ),
                    )
                    MoodChoices(selectedMood = selectedMood, onSelect = { selectedMood = it })
                }
            }
        }

        val accent = KladdeDarkColors.accent

        val monthTab = compose.onNodeWithText("Month")
        assertFalse("Segmented option should not show accent focus ring before focus", monthTab.hasBorderColor(accent))
        monthTab.focusInKeyboardMode()
        assertTrue("Segmented option missing accent focus ring", monthTab.hasBorderColor(accent))
        monthTab.performClick().assertIsSelected()
        assertEquals(1, selectedSegment)

        val goodLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.mood_good)
        val moodChoice = compose.onNodeWithText(goodLabel)
        assertFalse("Mood choice should not show accent focus ring before focus", moodChoice.hasBorderColor(accent))
        moodChoice.focusInKeyboardMode()
        assertTrue("Mood choice missing accent focus ring", moodChoice.hasBorderColor(accent))
        moodChoice.performClick().assertIsSelected()
        assertEquals(4, selectedMood)
    }

    @Test
    fun profileLinkRendersFocusRingAndRemainsClickable() {
        var bookmarksOpened = false
        val owner = ProfileEntity(name = "Robin", createdMs = 1L, updatedMs = 1L)

        compose.setContent {
            KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                OwnerProfileScreen(
                    owner = owner,
                    avatar = null,
                    onSettings = {},
                    onClose = {},
                    onBookmarks = { bookmarksOpened = true },
                )
            }
        }

        val accent = KladdeLightColors.accent
        val bookmarksLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.social_bookmarks)
        val link = compose.onNodeWithText(bookmarksLabel).performScrollTo()
        assertFalse("ProfileLink should not show accent focus ring before focus", link.hasBorderColor(accent))
        link.focusInKeyboardMode()
        assertTrue("ProfileLink missing accent focus ring", link.hasBorderColor(accent))
        link.performClick()
        assertTrue(bookmarksOpened)
    }

    @Test
    fun feedDateHeadingRendersFocusRingAndRemainsClickable() {
        var openedDay: String? = null
        val clock = FeedClock(LocalDate.parse("2026-10-21"), is24Hour = true, locale = Locale.ENGLISH)

        compose.setContent {
            KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                FeedDayHeader(
                    day = FeedDaySummary("2026-10-21", entries = 2, photos = 0),
                    clock = clock,
                    actions = FeedActions(profile = {}, openDay = { openedDay = it }),
                    openJump = {},
                )
            }
        }

        val accent = KladdeLightColors.accent
        val heading = compose.onNodeWithContentDescription("Today", substring = true)
        assertFalse("FeedDateHeading should not show accent focus ring before focus", heading.hasBorderColor(accent))
        heading.focusInKeyboardMode()
        assertTrue("FeedDateHeading missing accent focus ring", heading.hasBorderColor(accent))
        heading.performClick()
        assertEquals("2026-10-21", openedDay)
    }

    @Test
    fun settingsChoicePanelRendersFocusRingAndUpdatesSelection() {
        var settings by mutableStateOf(JournalSettings(PortablePreferences(), LocalSecurityPreferences(), null))

        compose.setContent {
            KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                SettingsScreen(
                    settings = settings,
                    busy = false,
                    error = null,
                    onUpdatePortable = { settings = settings.copy(portable = it) },
                    onUpdateSecurity = { settings = settings.copy(security = it) },
                    onLockNow = {},
                    onRestore = {},
                    onClose = {},
                )
            }
        }

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(ctx.getString(R.string.settings_theme)).performScrollTo().performClick()

        val darkOption = compose.onNodeWithText(ctx.getString(R.string.settings_dark))
        darkOption.focusInKeyboardMode()
        assertTrue("Settings choice panel missing accent focus ring", darkOption.hasBorderColor(KladdeLightColors.accent))
        darkOption.performClick()
        assertEquals(AppThemeMode.DARK, settings.portable.resolvedThemeMode())
    }

    @Test
    fun reminderWeekdayChipsAndStepChipsRenderFocusRingAndKeepSemantics() {
        val schedule = ReminderSchedule("m1", 8 * 60, 0b0011111, true, 1, 1L, 1L)
        val fixedNow = Instant.parse("2026-10-24T12:00:00Z").atZone(ZoneId.of("UTC"))
        var savedMinute = -1

        compose.setContent {
            KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                RemindersScreen(
                    state =
                        RemindersScreenState(
                            schedules = listOf(schedule),
                            notificationsAllowed = true,
                            now = fixedNow,
                        ),
                    onSave = { _, minute, _, _ -> savedMinute = minute },
                    onToggleEnabled = { _, _ -> },
                    onDelete = {},
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onClose = {},
                )
            }
        }

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onAllNodesWithText(ctx.getString(R.string.reminder_edit))[0].performClick()

        val accent = KladdeLightColors.accent
        val stepChip = compose.onNodeWithContentDescription(ctx.getString(R.string.reminder_hour_plus_desc))
        assertFalse("StepChip should not show accent focus ring before focus", stepChip.hasBorderColor(accent))
        stepChip.focusInKeyboardMode()
        assertTrue("StepChip missing accent focus ring", stepChip.hasBorderColor(accent))
        stepChip.performClick()

        val sundayChip = compose.onNodeWithText(ctx.getString(R.string.reminder_day_sun))
        sundayChip.assertIsOff()
        assertFalse("Weekday chip should not show accent focus ring before focus", sundayChip.hasBorderColor(accent))
        sundayChip.focusInKeyboardMode()
        assertTrue("Weekday chip missing accent focus ring", sundayChip.hasBorderColor(accent))
        sundayChip.performClick().assertIsOn()

        compose.onNodeWithText(ctx.getString(R.string.reminder_save)).performClick()
        assertEquals(9 * 60, savedMinute)
    }

    private fun SemanticsNodeInteraction.focusInKeyboardMode(): SemanticsNodeInteraction {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.waitForIdle()
        return requestFocus().assertIsFocused()
    }

    private fun SemanticsNodeInteraction.hasBorderColor(target: Color): Boolean {
        val pixels = captureToImage().toPixelMap()
        val bandHeight = (pixels.height / 5).coerceAtLeast(1)
        val midXStart = (pixels.width * 2 / 5).coerceAtLeast(0)
        val midXEnd = (pixels.width * 3 / 5).coerceAtMost(pixels.width - 1)
        return pixels.containsNearColorInRegion(
            target = target,
            xRange = midXStart..midXEnd,
            yRange = 0 until bandHeight,
        )
    }

    private fun PixelMap.containsNearColorInRegion(
        target: Color,
        xRange: IntRange,
        yRange: IntRange,
        tolerance: Float = 0.08f,
    ): Boolean {
        for (y in yRange) {
            for (x in xRange) {
                val c = this[x, y]
                if (abs(c.red - target.red) <= tolerance &&
                    abs(c.green - target.green) <= tolerance &&
                    abs(c.blue - target.blue) <= tolerance
                ) {
                    return true
                }
            }
        }
        return false
    }
}
