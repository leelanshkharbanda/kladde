package com.kladde.app.moods

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerPanel
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.EntryEditScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class MoodJournalTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lowestMoodSavesAloneAndTextMoodPromptSavesOneDatedEntryEach() =
        withJournal { journal ->
            journal.mount()
            chooseMood(R.string.mood_very_bad)
            node(R.string.action_done).performScrollTo().performClick()
            node(R.string.mood_very_bad).assertExists()
            save().assertIsEnabled().performTouchInput { longClick() }
            journal.awaitPublication { it.size == 1 }

            compose.onNodeWithContentDescription(label(R.string.composer_hint)).performTextInput("Walked through the park")
            save().assertIsEnabled().performClick()
            node(R.string.mood_good).performScrollTo().performClick().assertIsSelected()
            node(R.string.action_done).performScrollTo().performClick()
            journal.awaitPublication { it.size == 2 }

            journal.reopen()
            val saved = journal.published().sortedBy { it.body }
            assertEquals(listOf("" to 1, "Walked through the park" to 4), saved.map { it.body to it.mood })
            assertEquals(listOf("2026-10-21", "2026-10-21"), saved.map { it.localDay })
            assertEquals(emptyList<EntryEntity>(), journal.published("2026-10-20"))
            assertNull(journal.durableMood())

            journal.mount(DraftSlot.Edit(saved.first().id))
            node(R.string.mood_very_bad).assertExists()
            journal.mount(DraftSlot.Edit(saved.last().id))
            node(R.string.mood_good).assertExists()
            node(R.string.detail_save_changes).assertIsEnabled()
        }

    @Test
    fun cancellingClearKeepsTheOriginalAndAnAcceptedClearNeedsReplacementContent() =
        withJournal { journal ->
            journal.mount()
            chooseMood(R.string.mood_bad)
            node(R.string.action_done).performScrollTo().performClick()
            save().performTouchInput { longClick() }
            journal.awaitPublication { it.size == 1 }
            val original = journal.published().single()

            journal.mount(DraftSlot.Edit(original.id))
            openMood(editing = true)
            node(R.string.composer_clear_mood).performScrollTo().performClick()
            compose.onNodeWithContentDescription(label(R.string.action_cancel)).performClick()
            node(R.string.mood_bad).assertExists()
            node(R.string.detail_save_changes).assertIsEnabled()

            openMood(editing = true)
            node(R.string.composer_clear_mood).performScrollTo().performClick()
            node(R.string.action_done).performScrollTo().performClick()
            node(R.string.composer_empty_edit).assertExists()
            node(R.string.detail_save_changes).assertIsNotEnabled()
            assertEquals(original, journal.published().single())

            chooseMood(R.string.mood_very_good, editing = true)
            node(R.string.action_done).performScrollTo().performClick()
            node(R.string.composer_empty_edit).assertDoesNotExist()
            node(R.string.detail_save_changes).assertIsEnabled().performClick()
            journal.awaitPublication { it.singleOrNull()?.mood == 5 }
            val revised = journal.published().single()
            assertEquals(original.id, revised.id)
            assertEquals("", revised.body)
            assertEquals(original.localDay, revised.localDay)
        }

    @Test
    fun losingTheUnlockedRouteDropsThePreviewAndKeepsTheAcceptedDraft() =
        withJournal { journal ->
            val oldEditor = journal.mount()
            chooseMood(R.string.mood_okay)
            node(R.string.action_done).performScrollTo().performClick()
            compose.waitUntil(8_000) { journal.durableMood() == 3 }

            chooseMood(R.string.mood_very_good)
            val dismissed = oldEditor.state.value.panel as ComposerPanel.Mood
            journal.reopen()
            compose.onNodeWithText("Fixture is locked").assertExists()
            compose.onNodeWithContentDescription(label(R.string.composer_mood)).assertDoesNotExist()
            compose.runOnIdle { oldEditor.acceptMood(dismissed) }
            assertEquals(3, journal.durableMood())
            assertEquals(emptyList<EntryEntity>(), journal.published())

            journal.mount()
            node(R.string.mood_okay).assertExists()
            save().performTouchInput { longClick() }
            journal.awaitPublication { it.singleOrNull()?.mood == 3 }
            assertEquals("", journal.published().single().body)
        }

    private fun openMood(editing: Boolean) {
        if (editing) {
            compose.onNodeWithContentDescription(label(R.string.composer_mood)).performClick()
        } else {
            compose.onNodeWithContentDescription(label(R.string.composer_add)).performClick()
            node(R.string.composer_mood).performScrollTo().performClick()
        }
    }

    private fun chooseMood(
        name: Int,
        editing: Boolean = false,
    ) {
        openMood(editing)
        node(name).performScrollTo().performClick().assertIsSelected()
    }

    private fun save() = compose.onNodeWithContentDescription(label(R.string.composer_save))

    private fun node(name: Int) = compose.onNodeWithText(label(name))

    private fun label(name: Int) = ApplicationProvider.getApplicationContext<Context>().getString(name)

    private fun withJournal(check: (Journal) -> Unit) =
        Journal().use { journal ->
            compose.setContent {
                KladdeTheme(darkTheme = true, reducedMotion = true) {
                    val controller = journal.mounted.value
                    val editId = controller?.editEntryId
                    when {
                        controller == null -> {
                            Text("Fixture is locked")
                        }

                        editId != null -> {
                            EntryEditScreen(
                                editId,
                                controller,
                                journal.entries,
                                journal.preferences,
                                onClose = { journal.mounted.value = null },
                                onSaved = { journal.mounted.value = null },
                            )
                        }

                        else -> {
                            ComposerBar(controller, journal.preferences, collapse = false, availableHeight = 440.dp)
                        }
                    }
                }
            }
            check(journal)
        }

    private inner class Journal : AutoCloseable {
        private val storage = MoodJournalDatabase(ApplicationProvider.getApplicationContext())
        private var database = runBlocking { storage.reopen() }
        private var route = newScope()
        private val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:30:00Z"), ZoneId.of("Asia/Kolkata"))
        val mounted = mutableStateOf<ComposerController?>(null)
        val preferences = PortablePreferences(promptMoodOnSave = true, promptTagsOnSave = false)
        val entries get() = EntriesRepository(database)

        fun mount(slot: DraftSlot = DraftSlot.New): ComposerController {
            val controller =
                compose.runOnIdle {
                    route.cancel()
                    route = newScope()
                    ComposerController(VaultComposerDrafts(entries, slot), route, moment = { moment }).also { mounted.value = it }
                }
            compose.waitUntil(8_000) { controller.state.value.editable }
            return controller
        }

        fun published(day: String = "2026-10-21") = runBlocking { database.entryDao().getDayEntries(day) }

        fun awaitPublication(expected: (List<EntryEntity>) -> Boolean) {
            compose.waitUntil(8_000) {
                val problem =
                    mounted.value
                        ?.state
                        ?.value
                        ?.problem
                check(problem == null) { "Composer reported $problem before publication" }
                expected(published())
            }
        }

        fun durableMood() = runBlocking { entries.recover(DraftSlot.New)?.payload?.mood }

        fun reopen() {
            retire()
            database = runBlocking { storage.reopen() }
        }

        private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private fun retire() {
            compose.runOnIdle {
                mounted.value = null
                route.cancel()
            }
            compose.waitForIdle()
        }

        override fun close() {
            retire()
            storage.close()
        }
    }
}
