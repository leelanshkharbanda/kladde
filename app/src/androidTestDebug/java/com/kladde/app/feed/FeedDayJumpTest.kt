package com.kladde.app.feed

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@RunWith(AndroidJUnit4::class)
class FeedDayJumpTest {
    @get:Rule val compose = createComposeRule()

    private val generation = "synthetic-day-jump"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun longPressShowsOnlySavedDaysAndJumpMovesToTheChosenHeader() {
        val newer = LocalDate.of(2026, 10, 21)
        val older = newer.minusDays(3)
        val rows = listOf(entry(0, newer, 720)) + List(10) { entry(it + 1, older, 720 - it) }
        withFeed(rows) { position ->
            val newestHeader = header(newer, 1)
            compose.waitUntil(8_000) {
                compose.onAllNodesWithContentDescription(newestHeader).fetchSemanticsNodes().size == 1 &&
                    compose.runOnIdle { position.read(generation)?.cursor?.day == newer.toString() }
            }
            val before = compose.runOnIdle { checkNotNull(position.read(generation)) }
            compose.onNodeWithContentDescription(newestHeader).assertIsDisplayed().performTouchInput { longClick() }
            val jump = context.getString(R.string.feed_jump)
            compose.onNode(hasText(jump) and hasAnyAncestor(isPopup())).assertIsDisplayed().performClick()
            waitForSheetText(date(older))
            compose.onNode(inSheet(date(newer))).assertIsDisplayed()
            compose.onNode(inSheet(date(newer.minusDays(1)))).assertDoesNotExist()
            compose.onNode(inSheet(date(newer.minusDays(2)))).assertDoesNotExist()

            pressBack()
            compose.waitUntil(8_000) { compose.onAllNodes(inSheet(date(older))).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertEquals(before, position.read(generation)) }
            compose.onNodeWithContentDescription(newestHeader).assertIsDisplayed()

            openFromToolbar()
            waitForSheetText(date(older))
            compose.onNode(inSheet(date(older))).performClick()
            compose.waitUntil(8_000) {
                compose.runOnIdle {
                    position.read(generation)?.let { it.atHeader && it.cursor.day == older.toString() } == true
                }
            }
            compose.onNode(inSheet(date(older))).assertDoesNotExist()
            compose.onNodeWithContentDescription(header(older, 10)).assertIsDisplayed()
            compose.onNodeWithText(rows[1].body).assertIsDisplayed()
        }
    }

    @Test
    fun aBlankFeedHasAnEmptyDayPickerAndBackLeavesTheFeedBlank() {
        withFeed(emptyList()) { position ->
            val emptyFeed = context.getString(R.string.feed_empty_hint)
            val emptyPicker = context.getString(R.string.feed_no_days)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(emptyFeed).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(emptyFeed).assertIsDisplayed()
            openFromToolbar()
            waitForSheetText(emptyPicker)
            compose.onNode(inSheet(emptyPicker)).assertIsDisplayed()
            pressBack()
            compose.waitUntil(8_000) { compose.onAllNodes(inSheet(emptyPicker)).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(emptyFeed).assertIsDisplayed()
            compose.runOnIdle { assertNull(position.read(generation)) }
        }
    }

    private fun openFromToolbar() {
        compose.onNodeWithContentDescription(context.getString(R.string.feed_jump)).performClick()
    }

    private fun inSheet(text: String): SemanticsMatcher {
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, context.getString(R.string.feed_jump))
        return hasText(text) and hasAnyAncestor(isDialog() or pane)
    }

    private fun waitForSheetText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(inSheet(text)).fetchSemanticsNodes().size == 1 }
    }

    private fun date(day: LocalDate): String =
        day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(context.resources.configuration.locales[0]))

    private fun header(
        day: LocalDate,
        count: Int,
    ): String =
        context.getString(
            R.string.feed_day_summary,
            date(day),
            context.resources.getQuantityString(R.plurals.feed_entries_count, count, count),
        )

    private fun withFeed(
        rows: List<EntryEntity>,
        test: (FeedPosition) -> Unit,
    ) {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            runBlocking { rows.forEach { database.entryDao().insert(it) } }
            val repository = FeedRepository(database)
            val position = FeedPosition()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        FeedScreen(
                            repository,
                            position,
                            generation,
                            "Me",
                            null,
                            actions = FeedActions(profile = {}),
                            use24Hours = true,
                        )
                    }
                }
            }
            test(position)
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun entry(
        index: Int,
        day: LocalDate,
        minute: Int,
    ): EntryEntity {
        val time =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = "a1a1a1a1-0000-4000-8000-${index.toString().padStart(12, '0')}",
            body = "Synthetic journal entry $index.\nA second line.\nA third line.\nA fourth line.\nA fifth line.",
            localDay = day.toString(),
            minute = minute,
            occurredMs = time,
            zoneId = "UTC",
            offsetSec = 0,
            createdMs = time,
            updatedMs = time,
        )
    }
}
