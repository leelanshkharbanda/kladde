package com.kladde.app.social

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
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
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.TextSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryTextSharePreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun anArmedCurrentPreviewCancelsAndOnlyConfirmsTheExactSavedBody() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic root quote")
            val text = "Synthetic @Mira\nhttps://example.com"
            val reply = entry("76163358-4ba9-4365-8c04-01c967b3e94c", text, root.id)
            val entries = EntriesRepository(database)
            runBlocking {
                database.entryDao().insert(root)
                database.entryDao().insert(reply)
                val draft = checkNotNull(entries.begin(DraftSlot.Edit(reply.id)))
                val unsaved = "Synthetic unsaved edit"
                checkNotNull(
                    entries.autosave(
                        draft.stamp.id,
                        draft.stamp.revision + 1,
                        draft.payload.copy(body = unsaved, selection = TextSelection(unsaved.length, unsaved.length)),
                    ),
                )
            }
            val repository = DetailRepository(database)
            val social = SocialRepository(database)
            val confirmed = mutableListOf<Pair<Int, String>>()
            var chooserAvailable = true
            val host =
                EntryTextShareHost(isCurrent = { visible.value }) { revision, text ->
                    confirmed += revision to text
                    chooserAvailable
                }
            val capability = mutableStateOf<EntryTextShareHost?>(null)
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryDetailScreen(
                            reply.id,
                            repository,
                            entries,
                            onClose = {},
                            onEdit = {},
                            social = social,
                            onOpenRelatedEntry = {},
                            textShare = capability.value,
                        )
                    }
                }
            }
            waitForText(root.body)
            compose.onNodeWithContentDescription(label(R.string.feed_entry_options)).performClick()
            compose.onNodeWithText(label(R.string.social_preview_share)).assertDoesNotExist()
            compose.runOnIdle { capability.value = host }
            choosePreview()
            val ready = label(R.string.social_android_share_sheet)
            waitForText(ready)
            compose.onNodeWithContentDescription(label(R.string.action_cancel)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(ready).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertTrue(confirmed.isEmpty()) }

            openPreview()
            waitForText(ready)
            val changed = "$text\nA saved revision"
            val updated = reply.copy(body = changed, revision = reply.revision + 1)
            runBlocking { database.entryDao().update(updated) }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(ready).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertTrue(confirmed.isEmpty()) }

            openPreview()
            waitForText(ready)
            val nextRevision = updated.revision + 1
            runBlocking { database.entryDao().update(updated.copy(revision = nextRevision)) }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(ready).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertTrue(confirmed.isEmpty()) }

            openPreview()
            waitForText(ready)
            compose.onNodeWithText(ready).performClick()
            compose.runOnIdle {
                assertEquals(listOf(nextRevision to changed), confirmed)
                chooserAvailable = false
            }
            compose.onNodeWithText(ready).assertDoesNotExist()

            openPreview()
            waitForText(ready)
            compose.onNodeWithText(ready).performClick()
            waitForText(label(R.string.social_share_unavailable))
            compose.onNodeWithText(ready).assertDoesNotExist()
            compose.runOnIdle { assertEquals(List(2) { nextRevision to changed }, confirmed) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun unavailablePreviewDoesNotPresentAContinueButtonAndAValidPreviewShowsLiteralText() {
        val text = "Synthetic @Mira\nhttps://example.com"
        val shown = EntrySharePreview.TextOnly(text)
        val preview = mutableStateOf<EntrySharePreview>(EntrySharePreview.Unavailable)
        val confirmed = mutableListOf<EntrySharePreview.TextOnly>()
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                EntryTextSharePreviewSheet(preview.value, onCancel = {}, onContinue = { confirmed += it })
            }
        }
        waitForText(label(R.string.social_share_unavailable))
        val ready = label(R.string.social_android_share_sheet)
        compose.onNodeWithText(ready).assertDoesNotExist()
        compose.runOnIdle { preview.value = shown }
        waitForText(text)
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText(ready).performClick()
        compose.runOnIdle { assertEquals(listOf(shown), confirmed) }
    }

    private fun openPreview() {
        compose.onNodeWithContentDescription(label(R.string.feed_entry_options)).performClick()
        choosePreview()
    }

    private fun choosePreview() {
        compose.onNode(hasText(label(R.string.social_preview_share)) and hasAnyAncestor(isPopup())).performClick()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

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
