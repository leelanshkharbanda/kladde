package com.kladde.app.feed

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class FeedQuotePresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aReplyAndItsQuoteOpenDifferentIdsAndPromotionDropsOnlyTheQuote() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic parent entry", 608)
            val reply = entry("76163358-4ba9-4365-8c04-01c967b3e94c", "Synthetic child entry", 650, root.id)
            runBlocking {
                database.entryDao().insert(root)
                database.entryDao().insert(reply)
            }
            val feed = FeedRepository(database)
            val entries = EntriesRepository(database)
            val position = FeedPosition()
            val opened = mutableListOf<String>()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        FeedScreen(
                            feed,
                            position,
                            "synthetic-thread-feed",
                            "Me",
                            null,
                            actions = FeedActions(profile = {}, openEntry = { opened += it }),
                            use24Hours = true,
                        )
                    }
                }
            }

            val label = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.social_original_entry)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().size == 1 }
            compose.onAllNodesWithText(reply.body).assertCountEquals(1)
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.onNodeWithText(reply.body).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(listOf(root.id, reply.id), opened) }

            runBlocking {
                val impact = checkNotNull(entries.deletionImpact(root.id))
                assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(impact))
                assertNull(checkNotNull(database.entryDao().getById(reply.id)).parentId)
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(root.body).assertDoesNotExist()
            compose.onNodeWithText(reply.body).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(listOf(root.id, reply.id, reply.id), opened) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun entry(
        id: String,
        body: String,
        minute: Int,
        parentId: String? = null,
    ): EntryEntity {
        val day = LocalDate.of(2026, 12, 18)
        val instant =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = id,
            body = body,
            localDay = day.toString(),
            minute = minute,
            occurredMs = instant,
            zoneId = "UTC",
            offsetSec = 0,
            parentId = parentId,
            createdMs = instant,
            updatedMs = instant,
        )
    }
}
