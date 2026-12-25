package com.kladde.app.notes

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.TextSelection
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonDetailScreen
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersonNotesUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun profileNotesAddReopenAndCancelDeletionWithoutPublishingAJournalEntry() {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault = VaultSession(generation, key)
        try {
            val db = runBlocking { KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE) }
            val people = PeopleRepository(db)
            val notes = db.notes
            val (personId, category) =
                runBlocking {
                    val person = (people.create("iris", "Iris") as PersonWriteResult.Saved).personId
                    val category = (notes.saveCategory("Orchard") as CategoryWrite.Saved).categoryId
                    person to category
                }
            compose.setContent {
                KladdeTheme(darkTheme = true) {
                    PersonDetailScreen(
                        personId,
                        people,
                        db.media,
                        null,
                        {},
                        {},
                        {},
                        {},
                        onAddPost = { error("Notes Add must not open the journal composer") },
                        privateNotes = notes,
                        onClose = {},
                    )
                }
            }
            waitForText("Iris")
            compose.onNodeWithText(label(R.string.people_tab_entries)).assertIsDisplayed()
            compose
                .onNodeWithContentDescription(label(R.string.people_new_post, "iris"))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText(label(R.string.people_activity_dates)).assertDoesNotExist()
            profileScroll(2)
            tap(R.string.people_tab_notes)
            compose
                .onNodeWithContentDescription(label(R.string.private_notes_new))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            val sentinel = "PrivateOrchard"
            val field = hasSetTextAction() and hasText(label(R.string.private_notes_text))
            compose.onNode(field).performTextInput(sentinel)
            compose.onNode(field).performSemanticsAction(SemanticsActions.SetSelection) { setSelection ->
                assertTrue(setSelection(6, 2, true))
            }
            assertEquals(
                "Selection before opening a modal",
                TextRange(6, 2),
                compose.onNode(field).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange],
            )
            tap(R.string.private_notes_category_value, label(R.string.private_notes_uncategorized))
            compose.onNodeWithText("Orchard").performClick()
            tap(R.string.private_notes_select)
            assertEquals(
                "Selection after choosing the category",
                TextRange(6, 2),
                compose.onNode(field).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange],
            )
            tap(R.string.private_notes_cancel)
            tap(R.string.private_notes_keep)

            profileScroll(3)
            waitForText(label(R.string.private_notes_resume))
            runBlocking {
                val draft = checkNotNull(notes.recover(personId))
                assertEquals(NoteEditorText(sentinel, TextSelection(6, 2), category), draft.text)
                assertEquals(
                    0,
                    notes
                        .observe(personId)
                        .first()
                        ?.notes
                        ?.size,
                )
                assertEquals(0, db.entryDao().countAll())
            }
            tap(R.string.private_notes_resume)
            assertEquals(TextRange(6, 2), compose.onNode(field).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            tap(R.string.private_notes_save)
            profileScroll(5)
            waitForText(sentinel)
            val before =
                runBlocking {
                    assertNull(notes.recover(personId))
                    checkNotNull(notes.observe(personId).first()).notes.single()
                }
            runBlocking { check(notes.begin(personId, before.id) is OpenNoteEditor.Ready) }
            compose.onNodeWithContentDescription(label(R.string.private_notes_options)).performClick()
            tap(R.string.private_notes_delete)
            waitForText(label(R.string.private_notes_delete_copy))
            waitForText(label(R.string.private_notes_delete_editor))
            tap(R.string.private_notes_cancel)
            runBlocking {
                assertEquals(
                    before,
                    notes
                        .observe(personId)
                        .first()
                        ?.notes
                        ?.single(),
                )
                assertEquals(category, before.categoryId)
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds(sentinel))
                assertEquals(0, db.entryDao().countAll())
            }
        } finally {
            vault.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }

    private fun profileScroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)

    private fun label(
        id: Int,
        vararg args: Any,
    ) = context.getString(id, *args)

    private fun tap(
        id: Int,
        vararg args: Any,
    ) {
        val label = label(id, *args)
        waitForText(label)
        compose.onNode(hasClickAction() and hasText(label)).performClick()
    }

    private fun waitForText(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
    }
}
