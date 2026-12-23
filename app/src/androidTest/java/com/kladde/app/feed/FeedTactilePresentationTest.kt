package com.kladde.app.feed

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class FeedTactilePresentationTest {
    @get:Rule
    val compose = createComposeRule()

    private val clock = FeedClock(LocalDate.parse("2026-10-21"), is24Hour = true, locale = Locale.ENGLISH)

    @Test
    fun dayPillKeepsSavedDateAndOnlyOffersWorkingActions() {
        var jumps = 0
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                FeedDayHeader(
                    FeedDaySummary("2026-10-21", entries = 3, photos = 0),
                    clock,
                    FeedActions(profile = {}),
                    openJump = { jumps++ },
                )
            }
        }
        compose.onNodeWithContentDescription("Today", substring = true).performClick()
        compose.onNodeWithText("Today, 3 entries").assertIsDisplayed()
        compose.onNodeWithText("View map").assertDoesNotExist()
        compose.onNodeWithText("Jump to day").performClick()
        compose.runOnIdle { assertEquals(1, jumps) }
    }

    @Test
    fun realEntryTextAndMenuUseTheSameStableId() {
        val id = "3a9554e6-a5ec-4a34-85cb-54a9b3ac9e06"
        val row =
            EntryEntity(
                id = id,
                body = "The ferry left at sunrise.",
                localDay = "2026-10-21",
                minute = 435,
                occurredMs = 1792562700000,
                zoneId = "UTC",
                offsetSec = 0,
                createdMs = 1792562700000,
                updatedMs = 1792562700000,
            )
        val opened = mutableListOf<String>()
        compose.setContent {
            KladdeTheme(darkTheme = true, preferSolidPanels = true, reducedMotion = true) {
                FeedEntryRow(row, "Robin", null, clock, { opened.add(it) }, continuesDay = false)
            }
        }
        compose.onNodeWithText(row.body).performClick()
        compose.onNodeWithContentDescription("Entry options").performClick()
        compose.onNodeWithText("Open entry").performClick()
        compose.onNodeWithText("Bookmark").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(id, id), opened) }
    }
}
