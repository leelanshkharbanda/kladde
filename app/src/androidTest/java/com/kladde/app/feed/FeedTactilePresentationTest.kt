package com.kladde.app.feed

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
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
    fun ordinaryToolbarAnchorsItsDateControlToTheTitleWithoutOverlappingNavigation() {
        var jumps = 0
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                Box(Modifier.width(393.dp)) {
                    FeedToolbar("Robin", null, FeedActions(profile = {}, search = {}, calendar = {}), onJump = { jumps++ })
                }
            }
        }
        val title =
            compose
                .onNodeWithText("Journal")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val jump =
            compose
                .onNodeWithContentDescription("Jump to day")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        val date = jump.fetchSemanticsNode().boundsInRoot
        val profile = compose.onNodeWithContentDescription("Profile").fetchSemanticsNode().boundsInRoot
        val search = compose.onNodeWithContentDescription("Search").fetchSemanticsNode().boundsInRoot
        assertEquals(title.left, date.left, 1f)
        assertTrue(title.bottom <= date.top)
        assertTrue(profile.right <= title.left && date.right <= search.left)
        captureSyntheticFixture("feed-toolbar-ordinary")
        jump.performClick()
        compose.runOnIdle { assertEquals(1, jumps) }
    }

    @Test
    fun compactToolbarShowsJournalAndKeepsEveryActionReachableAtLargeText() {
        val tapped = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                KladdeTheme(reducedMotion = true) {
                    Box(Modifier.width(320.dp)) {
                        FeedToolbar(
                            "Robin",
                            null,
                            FeedActions(
                                profile = { tapped += "profile" },
                                search = { tapped += "search" },
                                calendar = { tapped += "calendar" },
                            ),
                            onJump = { tapped += "jump" },
                        )
                    }
                }
            }
        }
        val title =
            compose
                .onNodeWithText("Journal")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        compose.onNodeWithText("Jump to day", useUnmergedTree = true).assertIsDisplayed()
        val date = compose.onNodeWithContentDescription("Jump to day").fetchSemanticsNode().boundsInRoot
        assertTrue(title.right <= date.left || title.bottom <= date.top)
        captureSyntheticFixture("feed-toolbar-large")
        listOf("Profile", "Search", "Calendar", "Jump to day").forEach {
            compose
                .onNodeWithContentDescription(it)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
        }
        compose.runOnIdle { assertEquals(listOf("profile", "search", "calendar", "jump"), tapped) }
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

    @Test fun mediaLabelsAndSavedIndicatorDescribeActualEntryWithoutNewActions() {
        val row =
            EntryEntity(
                id = "mixed",
                body = "A journal moment",
                occurredMs = 1792562700000,
                zoneId = "UTC",
                offsetSec = 0,
                localDay = "2026-10-21",
                minute = 435,
                bookmarkedMs = 12L,
                createdMs = 1792562700000,
                updatedMs = 1792562700000,
            )
        val entry = mutableStateOf(row)
        val counts = mutableStateOf<FeedAttachmentCounts?>(FeedAttachmentCounts(row.id, 2, 1, 0))
        val opened = mutableListOf<String>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                FeedEntryRow(
                    entry.value,
                    "Robin",
                    null,
                    clock,
                    { opened += it },
                    continuesDay = false,
                    attachments = counts.value,
                )
            }
        }
        compose.onNodeWithText("2 photos · 1 voice note", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("feed-saved-mark").assertIsDisplayed()
        compose.onNodeWithContentDescription("Entry options, bookmarked").assertIsDisplayed()
        captureSyntheticFixture("feed-mixed-saved")
        compose.onNodeWithText(row.body).performClick()
        compose.runOnIdle {
            assertEquals(listOf(row.id), opened)
            entry.value = row.copy(body = "", mood = 4, bookmarkedMs = null)
            counts.value = FeedAttachmentCounts(row.id, 0, 1, 0)
        }
        compose.onNodeWithText("1 voice note", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("feed-saved-mark").assertDoesNotExist()
        compose.runOnIdle {
            entry.value = row.copy(body = "", mood = null)
            counts.value = FeedAttachmentCounts(row.id, 1, 0, 0)
        }
        compose.onNodeWithText("1 photo", useUnmergedTree = true).assertIsDisplayed()
        captureSyntheticFixture("feed-photo-only")
        compose.onNodeWithText("Attachment", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { counts.value = FeedAttachmentCounts(row.id, 0, 0, 1) }
        compose.onNodeWithText("Attachment", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            entry.value = row.copy(bookmarkedMs = null)
            counts.value = null
        }
        compose.onNodeWithText("1 photo", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Attachment", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { entry.value = row.copy(body = "", bookmarkedMs = null) }
        compose.onNodeWithText("Attachment", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun captureSyntheticFixture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("publicEvidenceCapture") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(
            Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37 &&
                context.packageName == "com.kladde.app.debug",
        )
        compose.waitForIdle()
        val folder = File(context.filesDir, "public_interface_evidence").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(folder, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
