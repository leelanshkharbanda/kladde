package com.kladde.app.notes

import android.content.Context
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.social.EntryTextShareHost
import com.kladde.app.social.SocialRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotesRelatedShareUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun relatedPostShareContainsOnlyPublishedJournalTextWhilePrivateNoteAndDraftExist() {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault = VaultSession(generation, key)
        try {
            val db = runBlocking { KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE) }
            val notes = db.notes
            val entries = EntriesRepository(db)
            val body = "@iris Walk from the depot"
            val id =
                runBlocking {
                    val people = PeopleRepository(db, notes)
                    val person = (people.create("iris", "Iris") as PersonWriteResult.Saved).personId
                    val start = checkNotNull(entries.begin(DraftSlot.New))
                    val staged =
                        checkNotNull(
                            entries.autosave(
                                start.stamp.id,
                                1,
                                start.payload.copy(
                                    body = body,
                                    selection = TextSelection(body.length, body.length),
                                    mentions = listOf(DraftMention(DraftIdentity.Existing(person), TextSpan(0, 5))),
                                ),
                            ),
                        )
                    val note = (notes.begin(person) as OpenNoteEditor.Ready).draft
                    val saved =
                        (
                            notes.autosave(note.id, 1, NoteEditorText("SavedNoteSentinel", TextSelection(), null))
                                as NoteAutosave.Saved
                        ).draft
                    check(notes.save(saved.stamp) is NoteWrite.Saved)
                    val pending = (notes.begin(person) as OpenNoteEditor.Ready).draft
                    check(
                        notes.autosave(pending.id, 1, NoteEditorText("UnpostedNoteSentinel", TextSelection(), null))
                            is NoteAutosave.Saved,
                    )
                    (entries.publish(staged.stamp) as PublishResult.Published).entryId
                }

            val sent = mutableListOf<String>()
            val host =
                EntryTextShareHost(isCurrent = { true }) { _, text ->
                    sent += text
                    true
                }
            val detail = DetailRepository(db)
            val social = SocialRepository(db)
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    EntryDetailScreen(
                        id,
                        detail,
                        entries,
                        onClose = {},
                        onEdit = {},
                        social = social,
                        onOpenRelatedEntry = {},
                        textShare = host,
                    )
                }
            }
            val options = context.getString(R.string.feed_entry_options)
            compose.waitUntil(8_000) {
                compose
                    .onAllNodes(
                        androidx.compose.ui.test
                            .hasContentDescription(options),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithContentDescription(options).performClick()
            val preview = context.getString(R.string.social_preview_share)
            compose.onNode(hasText(preview) and hasAnyAncestor(isPopup())).performClick()
            val chooser = context.getString(R.string.social_android_share_sheet)
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(chooser)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("SavedNoteSentinel").assertDoesNotExist()
            compose.onNodeWithText("UnpostedNoteSentinel").assertDoesNotExist()
            compose.onNodeWithText(chooser).performClick()
            compose.runOnIdle { assertEquals(listOf(body), sent) }
        } finally {
            vault.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }
}
