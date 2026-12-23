package com.kladde.app.social

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntrySocialPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun rootListsEachActualReplyOnceAndAReplyQuotesThatRootUntilPromoted() {
        val root = entry("root", "A quiet night.")
        val reply = entry("reply", "The rain finally stopped.", root.id)
        val promoted = reply.copy(parentId = null)
        val projection = mutableStateOf(ReplyThread(root, root, listOf(reply)))
        val opened = mutableListOf<String>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                EntryThread(projection.value, use24Hours = true, enabled = true, onOpenEntry = { opened += it })
            }
        }

        compose.onAllNodesWithText(reply.body).assertCountEquals(1)
        compose.onNodeWithText(reply.body).performClick()
        compose.runOnIdle { projection.value = ReplyThread(reply, root, listOf(reply)) }
        compose.onNodeWithText(root.body).performClick()
        compose.runOnIdle { projection.value = ReplyThread(promoted, promoted, emptyList()) }
        compose.onNodeWithText(root.body).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(reply.id, root.id), opened) }
    }

    @Test
    fun bookmarkReflectsActualSourceAndAsksForExplicitStateChange() {
        val current = mutableStateOf(entry("saved", "A late train."))
        val requests = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                EntryBookmarkAction(current.value, enabled = true) { id, bookmarked -> requests += id to bookmarked }
            }
        }
        compose.onNodeWithText(label(R.string.social_bookmark)).performClick().assertIsDisplayed()
        compose.runOnIdle { current.value = current.value.copy(bookmarkedMs = 1L) }
        compose.onNodeWithText(label(R.string.social_remove_bookmark)).performClick()
        compose.runOnIdle { assertEquals(listOf("saved" to true, "saved" to false), requests) }
    }

    private fun label(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun entry(
        id: String,
        body: String,
        parent: String? = null,
    ) = EntryEntity(
        id = id,
        body = body,
        occurredMs = 1796922600000L,
        zoneId = "Europe/Berlin",
        offsetSec = 3600,
        localDay = "2026-12-10",
        minute = 1090,
        parentId = parent,
        createdMs = 1796922600000L,
        updatedMs = 1796922600000L,
    )
}
