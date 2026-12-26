package com.kladde.app.feed

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.moods.MoodJournalDatabase
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.testing.enableLegacyAdjustResizeForTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@RunWith(AndroidJUnit4::class)
class TodaySaveReceiptTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val generation = "synthetic-today-save"
    private val token = "Synthetic capture receipt check"

    @Test
    fun freshEmptyFeedPublishesAndExposesTheSavedCard() = exercise(scrolled = false)

    @Test
    fun olderFeedReceiptOpensExactSavedEntryAndBackPreservesReadingAnchor() = exercise(scrolled = true)

    private fun exercise(scrolled: Boolean) {
        val fixture = MoodJournalDatabase(context)
        val database = runBlocking { fixture.reopen() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        try {
            val today = LocalDate.now()
            val older = today.minusDays(2)
            val entries = EntriesRepository(database)
            if (scrolled) {
                runBlocking {
                    repeat(62) { i -> database.entryDao().insert(entry(i, if (i < 32) today.minusDays(1) else older)) }
                }
            }
            val repository = FeedRepository(database)
            val position = FeedPosition()
            val opened = mutableListOf<String>()
            val detail = mutableStateOf<String?>(null)
            val details = DetailRepository(database)
            val writer = ComposerController(VaultComposerDrafts(entries), scope)
            compose.runOnUiThread {
                compose.activity.enableEdgeToEdge()
                compose.activity.window.enableLegacyAdjustResizeForTest()
            }
            compose.setContent {
                if (visible.value) {
                    KladdeTheme(reducedMotion = true, preferSolidPanels = true) {
                        val open: (String) -> Unit = { id ->
                            opened += id
                            detail.value = id
                        }
                        BackHandler(enabled = detail.value != null) { detail.value = null }
                        val target = detail.value
                        if (target != null) {
                            EntryDetailScreen(
                                target,
                                details,
                                entries,
                                onClose = { detail.value = null },
                                onEdit = {},
                                use24Hours = true,
                            )
                        } else {
                            FeedScreen(
                                repository,
                                position,
                                generation,
                                "Synthetic owner",
                                null,
                                actions = FeedActions(profile = {}, openEntry = open),
                                use24Hours = true,
                                editor = { collapsed, height ->
                                    ComposerBar(writer, PortablePreferences(), collapsed, height, openEntry = open)
                                },
                            )
                        }
                    }
                }
            }
            compose.waitUntil(
                8_000,
            ) { writer.state.value.editable && compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }

            if (scrolled) {
                jump(older)
                compose.waitUntil(8_000) {
                    compose.runOnIdle { position.read(generation)?.cursor?.day == older.toString() }
                }
                compose.onNodeWithTag("journal-feed").performTouchInput {
                    swipe(
                        start = Offset(center.x, height * 0.60f),
                        end = Offset(center.x, height * 0.32f),
                        durationMillis = 450,
                    )
                }
                compose.waitUntil(8_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithText(label(R.string.composer_hint)).assertIsDisplayed().performTouchInput { click(center) }
            } else {
                compose.onNodeWithText(label(R.string.feed_empty_hint)).assertIsDisplayed()
            }
            val field = compose.onNode(hasSetTextAction())
            compose.waitUntil(8_000) { runCatching { field.assertIsDisplayed() }.isSuccess }
            field.assertIsDisplayed().performClick()
            field.performTextInput(token)
            val save = compose.onNodeWithContentDescription(label(R.string.composer_save))
            save.assertIsDisplayed().assertIsEnabled()
            val before = compose.runOnIdle { position.read(generation) }
            if (scrolled) assertEquals(older.toString(), before?.cursor?.day)
            assertTrue(runBlocking { database.entryDao().getDayEntries(today.toString()).isEmpty() })

            save.performClick()
            compose.waitUntil(8_000) {
                val problem = writer.state.value.problem
                check(problem == null) { "Composer reported $problem before publication" }
                compose.onAllNodes(hasText(label(R.string.composer_saved), substring = false)).fetchSemanticsNodes().isNotEmpty()
            }
            val receipt = compose.onNodeWithText(label(R.string.composer_saved)).assertIsDisplayed()
            val add = compose.onNodeWithContentDescription(label(R.string.composer_add)).assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.composer_voice)).assertIsDisplayed()
            val viewBounds =
                compose
                    .onNodeWithText(label(R.string.composer_view_entry))
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val addBounds = add.getUnclippedBoundsInRoot()
            val receiptBounds = receipt.getUnclippedBoundsInRoot()
            assertTrue(
                "Receipt should share the action rail",
                receiptBounds.top < addBounds.bottom &&
                    receiptBounds.bottom > addBounds.top && viewBounds.top < addBounds.bottom &&
                    viewBounds.bottom > addBounds.top,
            )
            assertTrue(viewBounds.bottom - viewBounds.top >= 48.dp)
            val saved = runBlocking { database.entryDao().getDayEntries(today.toString()) }.single()
            assertEquals(token, saved.body)
            assertNull(runBlocking { entries.recover(DraftSlot.New) })
            compose.onNodeWithTag("journal-feed").assertIsDisplayed()
            if (scrolled) {
                assertEquals(before, compose.runOnIdle { position.read(generation) })
                assertTrue("The saved entry should not already be visible", !displayed(token))
                val view = compose.onNodeWithText(label(R.string.composer_view_entry))
                view.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.waitUntil(8_000) { displayed(token) }
                compose.onNodeWithTag("journal-feed").assertDoesNotExist()
                compose.runOnIdle { assertEquals(listOf(saved.id), opened) }
                compose.onNodeWithText(token).assertIsDisplayed()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) {
                    compose.onAllNodes(hasText(label(R.string.composer_saved))).fetchSemanticsNodes().isEmpty() &&
                        compose.runOnIdle { detail.value == null && position.read(generation) == before }
                }
                compose.onNodeWithTag("journal-feed").assertIsDisplayed()
                assertEquals(before, compose.runOnIdle { position.read(generation) })
                assertTrue("Back to the older journal should not jump to today's entry", !displayed(token))
                assertNull(writer.state.value.posted)
                record("exactCardId=true receiptTap=1 backPreservedDay=${before?.cursor?.day} backPreservedOffset=${before?.offset}")
            } else {
                compose.waitUntil(8_000) { displayed(token) }
                compose.onNodeWithText(token).assertIsDisplayed()
                compose.runOnIdle { assertEquals(emptyList<String>(), opened) }
                record("freshCardVisible=true automaticNavigation=false")
            }
            assertEquals(listOf(saved), runBlocking { database.entryDao().getDayEntries(today.toString()) })
            assertNull(runBlocking { entries.recover(DraftSlot.New) })
            if (!scrolled) {
                val next = "A second quick synthetic thought"
                val freshField = compose.onNode(hasSetTextAction())
                freshField.assertIsDisplayed().performTouchInput { click(center) }
                compose.waitUntil(8_000) { runCatching { freshField.assertIsFocused() }.isSuccess }
                compose.onNodeWithText(label(R.string.composer_saved)).assertDoesNotExist()
                freshField.performTextInput(next)
                compose
                    .onNodeWithContentDescription(label(R.string.composer_save))
                    .assertIsDisplayed()
                    .assertIsEnabled()
                    .performTouchInput { click(center) }
                compose.waitUntil(8_000) { runBlocking { database.entryDao().getDayEntries(today.toString()).size == 2 } }
                assertEquals(
                    setOf(token, next),
                    runBlocking {
                        database
                            .entryDao()
                            .getDayEntries(today.toString())
                            .map { it.body }
                            .toSet()
                    },
                )
            }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            scope.cancel()
            fixture.close()
        }
    }

    private fun jump(day: LocalDate) {
        compose.onNodeWithContentDescription(label(R.string.feed_jump)).assertIsDisplayed().performClick()
        val text = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(context.resources.configuration.locales[0]))
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(R.string.feed_jump))
        val option = hasText(text) and hasAnyAncestor(isDialog() or pane)
        compose.waitUntil(8_000) { compose.onAllNodes(option).fetchSemanticsNodes().size == 1 }
        compose.onNode(option).assertIsDisplayed().performClick()
        compose.waitUntil(8_000) { compose.onAllNodes(option).fetchSemanticsNodes().isEmpty() }
    }

    private fun displayed(text: String) =
        runCatching {
            compose.onNodeWithText(text).assertIsDisplayed()
        }.isSuccess

    private fun label(id: Int) = context.getString(id)

    private fun record(message: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply { putString("stream", "\nTODAY_SAVE_RECEIPT $message\n") },
        )

    private fun entry(
        index: Int,
        day: LocalDate,
    ): EntryEntity {
        val minute = 720 - index
        val time =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = "a1a1a1a1-0000-4000-8000-${index.toString().padStart(12, '0')}",
            body = "Synthetic older journal entry $index.\nA second line.\nA third line.",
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
