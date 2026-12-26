package com.kladde.app.people

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.MentionEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.TextSelection
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.notes.NoteAutosave
import com.kladde.app.notes.NoteEditorText
import com.kladde.app.notes.NoteWrite
import com.kladde.app.notes.OpenNoteEditor
import com.kladde.app.notes.stamp
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersonHistoryQuietPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Same synthetic data and route/actions for before/after; does not assume the new geometry. */
    @Test
    fun realAvatarEntriesDayFilterAndPrivateNotesRemainReachable(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val people = PeopleRepository(db)
                val personId = (people.create("iris", "Iris Sample") as PersonWriteResult.Saved).personId
                val portrait =
                    ByteArrayOutputStream().use { bytes ->
                        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                        canvas.drawColor(Color.rgb(20, 125, 135))
                        paint.color = Color.rgb(241, 203, 130)
                        canvas.drawCircle(32f, 24f, 12f, paint)
                        paint.color = Color.rgb(217, 91, 75)
                        canvas.drawOval(13f, 38f, 51f, 74f, paint)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                        bitmap.recycle()
                        bytes.toByteArray()
                    }
                assertNotNull(people.replacePortrait(personId, portrait, 64, 64))
                val today = LocalDate.now()
                val yesterday = today.minusDays(1)
                val recent = "@iris A quiet walk and coffee at the station."
                val older = "@iris We found the little bookshop before sunset."
                val latestId = UUID.randomUUID().toString()
                val olderId = UUID.randomUUID().toString()
                for ((day, id, body) in listOf(Triple(today, latestId, recent), Triple(yesterday, olderId, older))) {
                    val at = day.atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                    db.entryDao().insert(
                        EntryEntity(
                            id,
                            body,
                            at,
                            "UTC",
                            0,
                            day.toString(),
                            480,
                            createdMs = at,
                            updatedMs = at,
                        ),
                    )
                    db.peopleDao().insertMentions(listOf(MentionEntity(id, 0, 5, personId)))
                }
                val savedNote = "Iris prefers the quiet window table."
                val note = (db.notes.begin(personId) as OpenNoteEditor.Ready).draft
                val edited = (db.notes.autosave(note.id, 1, NoteEditorText(savedNote, TextSelection(), null)) as NoteAutosave.Saved).draft
                assertTrue(db.notes.save(edited.stamp) is NoteWrite.Saved)
                val repository = DetailRepository(db, fixture.session)
                val entries = EntriesRepository(db)
                val nav =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(KladdeRoute.PeopleDirectory)
                    }
                val mounted = mutableStateOf(true)
                val dark = mutableStateOf(false)
                var writeTarget: String? = null
                val context = InstrumentationRegistry.getInstrumentation().targetContext

                fun label(id: Int) = context.getString(id)

                fun await(text: String) =
                    compose.waitUntil(8_000) {
                        runCatching { compose.onNodeWithText(text).isDisplayed() }.getOrDefault(false)
                    }

                fun scroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)

                fun capture(name: String) {
                    if (InstrumentationRegistry.getArguments().getString("kladdePersonHistoryEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }

                fun awaitTab(label: String) =
                    compose.waitUntil(8_000) {
                        runCatching { compose.onNodeWithText(label).assertIsSelected() }.isSuccess
                    }

                fun assertFooter(write: String) {
                    val list = compose.onNodeWithTag("person-profile-list").fetchSemanticsNode().boundsInRoot
                    val add =
                        compose
                            .onNodeWithContentDescription(write)
                            .assertIsDisplayed()
                            .assertHeightIsAtLeast(48.dp)
                            .fetchSemanticsNode()
                            .boundsInRoot
                    val edit =
                        compose
                            .onNodeWithContentDescription(label(R.string.people_edit_title))
                            .assertIsDisplayed()
                            .assertHeightIsAtLeast(48.dp)
                            .fetchSemanticsNode()
                            .boundsInRoot
                    assertTrue(list.bottom <= minOf(add.top, edit.top))
                }
                try {
                    compose.setContent {
                        if (mounted.value) {
                            KladdeTheme(darkTheme = dark.value, reducedMotion = true) {
                                val position = checkNotNull(rememberPeopleNavigation(fixture.session))
                                val visible by nav.visible.collectAsState()
                                BackHandler(enabled = visible.canGoBack, onBack = nav::back)
                                when (val route = visible.route) {
                                    KladdeRoute.PeopleDirectory -> {
                                        PeopleDirectoryScreen(
                                            people,
                                            db.media,
                                            onOpenPerson = { nav.navigate(KladdeRoute.PersonDetail(it)) },
                                            onClose = nav::back,
                                            position = position.directory,
                                        )
                                    }

                                    is KladdeRoute.PersonDetail -> {
                                        PersonDetailScreen(
                                            route.personId,
                                            people,
                                            db.media,
                                            null,
                                            {},
                                            {},
                                            {},
                                            { nav.navigate(KladdeRoute.EntryDetail(it)) },
                                            onAddPost = { writeTarget = it.id },
                                            privateNotes = db.notes,
                                            onClose = nav::back,
                                            position = remember(route) { position.detail(route.personId) },
                                        )
                                    }

                                    is KladdeRoute.EntryDetail -> {
                                        EntryDetailScreen(
                                            route.entryId,
                                            repository,
                                            entries,
                                            onClose = nav::back,
                                            onEdit = {},
                                        )
                                    }

                                    else -> {
                                        Unit
                                    }
                                }
                            }
                        }
                    }
                    await("Iris Sample")
                    val count = context.resources.getQuantityString(R.plurals.people_entry_count, 2, 2)
                    compose.onNodeWithContentDescription("Iris Sample, @iris, $count").performTouchInput { click(center) }
                    await(recent)
                    scroll(0)
                    await("Iris Sample")
                    assertFooter(context.getString(R.string.people_new_post, "iris"))
                    capture("person-history-light-all.png")
                    compose.onAllNodesWithText(savedNote).assertCountEquals(0)

                    scroll(1)
                    compose
                        .onNodeWithText(label(R.string.people_activity_dates))
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                        .performClick()
                    val dayText =
                        yesterday.format(
                            DateTimeFormatter
                                .ofLocalizedDate(FormatStyle.FULL)
                                .withLocale(context.resources.configuration.locales[0]),
                        )
                    compose.onNodeWithText(dayText).performClick()
                    val selectedDay = context.getString(R.string.people_filtered_day, dayText)
                    val scopeLabel =
                        when (
                            context.resources.configuration.locales[0]
                                .language
                        ) {
                            "de" -> "Einträge"
                            "es" -> "Entradas"
                            else -> "Entries"
                        }
                    assertEquals("$scopeLabel: $dayText", selectedDay)
                    scroll(0)
                    await(older)
                    compose.onNodeWithText(selectedDay).assertIsDisplayed()
                    compose.onNodeWithText(recent).assertDoesNotExist()
                    capture("person-history-light-filtered.png")
                    compose.onNodeWithText(older).performTouchInput { click(center) }
                    compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.EntryDetail(olderId) }
                    await(older)
                    pressBack()
                    await(older)
                    scroll(0)
                    compose.onNodeWithText(selectedDay).assertIsDisplayed()
                    capture("person-history-light-return.png")

                    compose.onNodeWithText(label(R.string.people_tab_notes)).performClick()
                    awaitTab(label(R.string.people_tab_notes))
                    await(savedNote)
                    // Notes are private context, not filtered by the retained entry date.
                    compose.onNodeWithText(selectedDay).assertIsDisplayed()
                    assertFooter(label(R.string.private_notes_new))
                    compose.onNodeWithText(older).assertDoesNotExist()
                    capture("person-history-light-notes.png")
                    pressBack()
                    awaitTab(label(R.string.people_tab_entries))
                    await(older)
                    scroll(0)
                    compose.onNodeWithText(selectedDay).assertIsDisplayed()
                    compose.onNodeWithText(selectedDay).performClick()
                    await(recent)
                    assertFooter(context.getString(R.string.people_new_post, "iris"))

                    compose.onNodeWithText(label(R.string.people_show_activity_grid)).performClick()
                    compose.onNodeWithText(label(R.string.people_hide_activity_grid)).assertIsSelected()
                    capture("person-history-light-grid.png")
                    compose.onNodeWithText(label(R.string.people_hide_activity_grid)).performClick()
                    compose.onNodeWithContentDescription(context.getString(R.string.people_new_post, "iris")).performClick()
                    compose.runOnIdle { assertEquals(personId, writeTarget) }
                    compose.onNodeWithContentDescription(label(R.string.people_edit_title)).performClick()
                    await(label(R.string.people_edit_title))
                    compose.onNodeWithText(label(R.string.action_cancel)).performClick()
                    await(recent)
                    compose.runOnIdle { dark.value = true }
                    scroll(0)
                    await(recent)
                    capture("person-history-dark-all.png")
                } finally {
                    compose.runOnIdle { mounted.value = false }
                    compose.waitForIdle()
                }
            }
        }
}
