package com.kladde.app.social

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookmarksScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun committedBookmarksAppearInSavedOrderAndOpenTheExactEntry() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val first = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic first bookmark")
            val second = entry("76163358-4ba9-4365-8c04-01c967b3e94c", "Synthetic second bookmark")
            runBlocking {
                database.entryDao().insert(first)
                database.entryDao().insert(second)
            }
            var now = 1_800_000_000_000L
            val repo = SocialRepository(database) { ++now }
            val bookmarks = repo.observeBookmarks()
            val opened = mutableListOf<String>()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) BookmarksScreen(bookmarks, onClose = {}, onOpenEntry = { opened += it })
                }
            }
            val empty = label(R.string.social_bookmarks_empty)
            waitForText(empty)
            compose.onNodeWithText(label(R.string.social_bookmarks_empty_hint)).assertIsDisplayed()

            runBlocking {
                assertTrue(repo.setBookmark(first.id, true))
                assertTrue(repo.setBookmark(second.id, true))
            }
            waitForText(first.body)
            waitForText(second.body)
            val newest = compose.onNodeWithText(second.body).assertIsDisplayed()
            val oldest = compose.onNodeWithText(first.body).assertIsDisplayed()
            assertTrue(newest.fetchSemanticsNode().boundsInRoot.top < oldest.fetchSemanticsNode().boundsInRoot.top)
            newest.performClick()
            compose.runOnIdle { assertEquals(listOf(second.id), opened) }

            runBlocking {
                assertTrue(repo.setBookmark(first.id, false))
                assertTrue(repo.setBookmark(second.id, false))
                assertNotNull(database.entryDao().getById(first.id))
                assertNotNull(database.entryDao().getById(second.id))
            }
            waitForText(empty)
            compose.onNodeWithText(first.body).assertDoesNotExist()
            compose.onNodeWithText(second.body).assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun unavailableIsNotEmptyAndRetryCanReachTheRealEmptyPresentation() {
        var attempt = 0
        val bookmarks =
            flow<List<EntryEntity>> {
                if (attempt++ == 0) error("Synthetic source failure")
                emit(emptyList())
            }
        var closed = false
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                BookmarksScreen(bookmarks, onClose = { closed = true }, onOpenEntry = {})
            }
        }
        val failure = label(R.string.social_bookmarks_failed)
        val empty = label(R.string.social_bookmarks_empty)
        waitForText(failure)
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.action_retry)).performClick()
        waitForText(empty)
        compose.onNodeWithText(failure).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun entry(
        id: String,
        body: String,
    ) = EntryEntity(
        id = id,
        body = body,
        occurredMs = 1_796_922_600_000L,
        zoneId = "Europe/Berlin",
        offsetSec = 3600,
        localDay = "2026-12-10",
        minute = 1090,
        createdMs = 1_796_922_600_000L,
        updatedMs = 1_796_922_600_000L,
    )
}
