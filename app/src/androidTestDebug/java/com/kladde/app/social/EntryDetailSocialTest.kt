package com.kladde.app.social

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryDetailSocialTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun detailAndMenuUpdateTheBookmarkAndReplyingFromAChildSelectsTheSavedRoot() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic root")
            val reply = entry("76163358-4ba9-4365-8c04-01c967b3e94c", "Synthetic reply", root.id)
            runBlocking {
                database.entryDao().insert(root)
                database.entryDao().insert(reply)
            }
            val detail = DetailRepository(database)
            val entries = EntriesRepository(database)
            val social = SocialRepository(database) { 1_800_000_000_000L }
            val opened = mutableListOf<String>()
            val replyRoots = mutableListOf<String>()
            val selected = mutableStateOf(root.id)
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryDetailScreen(
                            selected.value,
                            detail,
                            entries,
                            onClose = {},
                            onEdit = {},
                            social = social,
                            onOpenRelatedEntry = {
                                opened += it
                                selected.value = it
                            },
                            onReply = { replyRoots += it },
                        )
                    }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val bookmark = context.getString(R.string.social_bookmark)
            val remove = context.getString(R.string.social_remove_bookmark)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(bookmark).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(bookmark).performScrollTo().performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(remove).fetchSemanticsNodes().size == 1 }
            assertEquals(1_800_000_000_000L, runBlocking { database.entryDao().getById(root.id)?.bookmarkedMs })
            assertNull(runBlocking { database.entryDao().getById(reply.id)?.bookmarkedMs })

            compose.onNodeWithContentDescription(context.getString(R.string.feed_entry_options)).performScrollTo().performClick()
            compose.onNode(hasText(remove) and hasAnyAncestor(isPopup())).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(bookmark).fetchSemanticsNodes().size == 1 }
            assertNull(runBlocking { database.entryDao().getById(root.id)?.bookmarkedMs })

            compose.waitUntil(8_000) { compose.onAllNodesWithText(reply.body).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(reply.body).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(reply.id), opened) }
            val original = context.getString(R.string.social_original_entry)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(original).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(root.body).assertIsDisplayed()
            val followUp = context.getString(R.string.social_add_follow_up)
            compose
                .onNodeWithText(followUp)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            compose.runOnIdle { assertEquals(listOf(root.id), replyRoots) }
            compose.onNodeWithContentDescription(context.getString(R.string.feed_entry_options)).performScrollTo().performClick()
            compose.onNode(hasText(followUp) and hasAnyAncestor(isPopup())).performClick()
            compose.runOnIdle { assertEquals(listOf(root.id, root.id), replyRoots) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun replyEditorStopsShowingItsQuoteAndWriterWhenTheSavedRootDisappears() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic root awaiting a reply")
            runBlocking { database.entryDao().insert(root) }
            val entries = EntriesRepository(database)
            val writer = "Synthetic editor marker"
            var closed = false
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryReplyScreen(root.id, entries, onClose = { closed = true }) {
                            Text(writer)
                        }
                    }
                }
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(root.body).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(writer).assertIsDisplayed()

            val impact = runBlocking { checkNotNull(entries.deletionImpact(root.id)) }
            assertEquals(DeleteResult.DELETED, runBlocking { entries.deleteConfirmed(impact) })
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val missing = context.getString(R.string.social_reply_unavailable)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(missing).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(root.body).assertDoesNotExist()
            compose.onNodeWithText(writer).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.action_back)).performClick()
            compose.runOnIdle { assertTrue(closed) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun entry(
        id: String,
        body: String,
        parent: String? = null,
    ) = EntryEntity(
        id = id,
        body = body,
        occurredMs = 1_796_922_600_000L,
        zoneId = "Europe/Berlin",
        offsetSec = 3600,
        localDay = "2026-12-10",
        minute = 1090,
        parentId = parent,
        createdMs = 1_796_922_600_000L,
        updatedMs = 1_796_922_600_000L,
    )
}
