package com.kladde.app.people

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MentionEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.MediaRepository
import com.kladde.app.notes.NotesRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PersonHistoryPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readsVisibleBodiesOnlyAndStopsHistoryWhileNotesAreOpen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val historyReads = AtomicInteger()
        val bodyReads = AtomicInteger()
        val largestBodyBatch = AtomicInteger()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, KladdeDatabase::class.java)
                .setQueryCallback({ sql, arguments ->
                    val query = sql.trimStart()
                    when {
                        query.startsWith("SELECT e.id, e.local_day, e.minute, e.mood") -> {
                            historyReads.incrementAndGet()
                        }

                        query.startsWith("SELECT e.id, e.body") -> {
                            bodyReads.incrementAndGet()
                            // Date (twice) and person are the remaining bound arguments.
                            largestBodyBatch.accumulateAndGet(arguments.size - 3) { old, ids -> maxOf(old, ids) }
                        }

                        else -> {
                            Unit
                        }
                    }
                }, Executor(Runnable::run))
                .build()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault = VaultSession(generation, key)
        val mounted = mutableStateOf(true)
        try {
            val people = PeopleRepository(db)
            val notes = NotesRepository(db, db.noteQueries(), vault)
            val media = runBlocking { MediaRepository.openForSession(context, db, vault) }
            val personId = runBlocking { (people.create("iris", "Iris") as PersonWriteResult.Saved).personId }
            val rows =
                List(180) { i ->
                    val day = LocalDate.of(2026, 10, 21).minusDays(i.toLong())
                    val time = day.atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                    EntryEntity(
                        "entry-$i",
                        "@iris Synthetic entry $i. " + "Quiet morning. ".repeat(32),
                        time,
                        "UTC",
                        0,
                        day.toString(),
                        480,
                        createdMs = time,
                        updatedMs = time,
                    )
                }
            runBlocking {
                db.withTransaction {
                    for (row in rows) {
                        db.entryDao().insert(row)
                        db.peopleDao().insertMentions(listOf(MentionEntity(row.id, 0, 5, personId)))
                    }
                }
                withTimeout(5_000) {
                    assertEquals(rows.map { it.id }, people.observeHistory(personId, day = null).first().map { it.id })
                }
            }
            var opened: String? = null
            compose.setContent {
                if (mounted.value) {
                    KladdeTheme(darkTheme = true) {
                        PersonDetailScreen(
                            personId,
                            people,
                            media,
                            null,
                            {},
                            {},
                            {},
                            { opened = it },
                            onAddPost = {},
                            privateNotes = notes,
                            onClose = {},
                        )
                    }
                }
            }

            fun scroll(index: Int) = compose.onNodeWithTag("person-profile-list").performScrollToIndex(index)

            fun waitFor(text: String) =
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
                }

            fun tab(label: Int) {
                scroll(2)
                compose.onNodeWithText(context.getString(label)).performClick()
            }
            waitFor("Iris")
            scroll(3)
            waitFor(rows.first().body)
            val edited = rows.first().copy(body = "@iris Updated visible body")
            runBlocking { db.entryDao().update(edited) }
            waitFor(edited.body)
            assertTrue(bodyReads.get() > 0)
            assertTrue(largestBodyBatch.get() in 1..32)

            tab(R.string.people_tab_notes)
            scroll(0)
            waitFor("Iris")
            compose.waitForIdle()
            val beforeNotesReads = historyReads.get() to bodyReads.get()
            val notePhaseBody = edited.copy(body = "@iris Updated while Notes was open")
            runBlocking {
                db.withTransaction {
                    db.entryDao().update(notePhaseBody)
                    val iris = checkNotNull(people.getPerson(personId))
                    db.peopleDao().updatePerson(iris.copy(displayName = "Iris while on Notes"))
                }
            }
            waitFor("Iris while on Notes") // Header observed the same commit while the Entries tab was inactive.
            compose.waitForIdle()
            assertEquals(beforeNotesReads, historyReads.get() to bodyReads.get())

            tab(R.string.people_tab_entries)
            scroll(3)
            waitFor(notePhaseBody.body)
            scroll(3 + rows.lastIndex)
            waitFor(rows.last().body)
            compose.onNodeWithText(rows.last().body).performClick()
            compose.runOnIdle { assertEquals(rows.last().id, opened) }
            assertTrue(largestBodyBatch.get() in 1..32)
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            vault.close()
            db.close()
            key.fill(0)
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
        }
    }
}
