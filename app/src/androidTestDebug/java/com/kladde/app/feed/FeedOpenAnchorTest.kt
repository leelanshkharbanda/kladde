package com.kladde.app.feed

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class FeedOpenAnchorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun openingAnEntryOrProfileSavesTheLatestLayoutBeforeLeavingFeed() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val rows = List(20, ::entry)
            runBlocking { rows.forEach { database.entryDao().insert(it) } }
            val feed = FeedRepository(database)
            val position = FeedPosition()
            val generation = "synthetic-feed"
            val opened = mutableListOf<Pair<String, FeedAnchor?>>()
            val profilePositions = mutableListOf<FeedAnchor?>()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    BackHandler(enabled = !visible.value) { visible.value = true }
                    if (visible.value) {
                        FeedScreen(
                            feed,
                            position,
                            generation,
                            "Me",
                            null,
                            FeedActions(
                                profile = {
                                    profilePositions += position.read(generation)
                                    visible.value = false
                                },
                                openEntry = {
                                    opened += it to position.read(generation)
                                    visible.value = false
                                },
                            ),
                            use24Hours = true,
                        )
                    }
                }
            }
            compose.waitUntil(8_000) { compose.runOnIdle { position.read(generation) != null } }
            val previous = compose.runOnIdle { checkNotNull(position.read(generation)) }
            assertEquals(rows[0].localDay, previous.cursor.day)

            val list = compose.onNodeWithTag("journal-feed")
            // One header and four posts on the newest day, then the prior day's header.
            list.performScrollToIndex(6)
            list.performSemanticsAction(SemanticsActions.ScrollBy) { action -> assertTrue(action(0f, 20f)) }
            compose.waitUntil(8_000) {
                compose.runOnIdle {
                    position.read(generation)?.let { it.cursor == rows[4].feedCursor && it.offset > 0 } == true
                }
            }
            val latest = compose.runOnIdle { checkNotNull(position.read(generation)) }
            val tapped = rows[5]
            val topBefore = compose.onNodeWithText(tapped.body).getUnclippedBoundsInRoot().top
            val entryAction =
                checkNotNull(
                    compose
                        .onNodeWithText(tapped.body)
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                        .config[SemanticsActions.OnClick]
                        .action,
                )

            // Hold the asynchronous observer's saved position behind the real layout for this main-thread event.
            compose.runOnIdle {
                position.save(generation, previous)
                assertTrue(entryAction())
                assertEquals(listOf(tapped.id to latest), opened)
            }

            fun backToSameRow() {
                list.assertDoesNotExist()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(tapped.body).fetchSemanticsNodes().any { it.boundsInRoot.height > 0f }
                }
                val restored =
                    compose
                        .onNodeWithText(tapped.body)
                        .assertIsDisplayed()
                        .getUnclippedBoundsInRoot()
                        .top
                assertEquals(topBefore.value, restored.value, 1f)
            }

            backToSameRow()
            compose.onNodeWithText(tapped.body).performTouchInput { this.click() }
            compose.runOnIdle { assertEquals(List(2) { tapped.id to latest }, opened) }
            backToSameRow()

            val profileLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.feed_profile)
            val openProfile =
                checkNotNull(
                    compose
                        .onNodeWithContentDescription(profileLabel)
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                        .config[SemanticsActions.OnClick]
                        .action,
                )
            compose.runOnIdle {
                position.save(generation, previous)
                assertTrue(openProfile())
                assertEquals(listOf(latest), profilePositions)
            }

            backToSameRow()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun entry(index: Int): EntryEntity {
        val day = LocalDate.of(2026, 12, 18).minusDays((index / 4).toLong())
        val minute = 720 - index
        val instant =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = "a1a1a1a1-0000-4000-8000-${index.toString().padStart(12, '0')}",
            body = "Synthetic dated entry $index.\nA short detail for the journal.\nOne last line.",
            occurredMs = instant,
            zoneId = "UTC",
            offsetSec = 0,
            localDay = day.toString(),
            minute = minute,
            createdMs = instant,
            updatedMs = instant,
        )
    }
}
