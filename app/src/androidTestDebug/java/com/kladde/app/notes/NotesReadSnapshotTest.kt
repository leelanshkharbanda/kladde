package com.kladde.app.notes

import android.content.Context
import android.database.DatabaseUtils
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class NotesReadSnapshotTest {
    @Test
    fun observerReadsTheCommittedBoardWithoutWaitingForAWriter() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val vault = VaultSession(generation, key)
            try {
                phase("open begin")
                val db = withTimeout(LIMIT_MS) { KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE) }
                val journalMode =
                    db.openHelper.readableDatabase.query("PRAGMA journal_mode").use { result ->
                        check(result.moveToFirst())
                        result.getString(0)
                    }
                val statementType = DatabaseUtils.getSqlStatementType(OBSERVE_NOTES_BOARD)
                phase("journal mode=$journalMode; notes statement type=$statementType")
                assertEquals(DatabaseUtils.STATEMENT_SELECT, statementType)
                phase("open complete; seed begin")
                val notes = db.notes
                val (person, categoryId, row) =
                    withTimeout(LIMIT_MS) {
                        val people = PeopleRepository(db, notes)
                        val person = (people.create("observer", "Synthetic person") as PersonWriteResult.Saved).personId
                        val other = (people.create("separate", "Other person") as PersonWriteResult.Saved).personId
                        val category = (notes.saveCategory("Before commit") as CategoryWrite.Saved).categoryId
                        val row = PersonNoteEntity(UUID.randomUUID().toString(), person, category, "Committed note", 1, 1)
                        db.peopleDao().insertNote(row)
                        db.peopleDao().insertNote(
                            PersonNoteEntity(UUID.randomUUID().toString(), other, category, "Other person's note", 1, 1),
                        )
                        Triple(person, category, row)
                    }
                phase("seed complete; missing observer begin")
                assertNull(withTimeout(LIMIT_MS) { notes.observe(UUID.randomUUID().toString()).first() })
                phase("missing observer complete; initial board begin")

                coroutineScope {
                    val reader = Channel<PersonNotes?>(Channel.UNLIMITED)
                    val initial = launch { notes.observe(person).collect { reader.send(it) } }
                    try {
                        val before = withTimeout(LIMIT_MS) { reader.receive() }
                        assertEquals("Before commit", before?.categories?.single()?.name)
                        assertEquals(listOf(row), before?.notes)
                        phase("initial board complete; writer begin")

                        val writerHeld = CompletableDeferred<Unit>()
                        val writerFinished = CompletableDeferred<Unit>()
                        val release = CountDownLatch(1)
                        val holding = AtomicBoolean(false)
                        val writer =
                            Thread({
                                try {
                                    // The SQLCipher writer remains on one native thread for the entire transaction.
                                    val sqlite = db.openHelper.writableDatabase
                                    sqlite.beginTransactionNonExclusive()
                                    try {
                                        sqlite.execSQL(
                                            "UPDATE note_category SET name=?, name_key=? WHERE id=?",
                                            arrayOf("After commit", "after commit", categoryId),
                                        )
                                        sqlite.execSQL(
                                            "UPDATE person_note SET body=?, updated_ms=? WHERE id=?",
                                            arrayOf<Any?>("New note", 2L, row.id),
                                        )
                                        holding.set(true)
                                        phase("writer holding uncommitted board")
                                        writerHeld.complete(Unit)
                                        check(release.await(LIMIT_MS, TimeUnit.MILLISECONDS)) {
                                            "Observer did not return while writer held the transaction"
                                        }
                                        sqlite.setTransactionSuccessful()
                                    } finally {
                                        holding.set(false)
                                        sqlite.endTransaction()
                                    }
                                    db.invalidationTracker.refreshAsync()
                                    phase("writer committed")
                                    writerFinished.complete(Unit)
                                } catch (failure: Throwable) {
                                    writerHeld.completeExceptionally(failure)
                                    writerFinished.completeExceptionally(failure)
                                }
                            }, "synthetic-note-writer")
                        writer.start()
                        try {
                            withTimeout(LIMIT_MS) { writerHeld.await() }
                            phase("concurrent observer begin")
                            val simultaneous = withTimeout(LIMIT_MS) { notes.observe(person).first() }
                            assertTrue("Writer must still hold the transaction", holding.get())
                            assertEquals(before, simultaneous)
                            phase("concurrent observer complete before writer commit")
                        } finally {
                            release.countDown()
                            writer.join(LIMIT_MS)
                            if (writer.isAlive) {
                                phase("writer still running after release")
                                writer.interrupt()
                            }
                        }
                        withTimeout(LIMIT_MS) { writerFinished.await() }
                        val after = withTimeout(LIMIT_MS) { reader.receive() }
                        assertEquals("After commit", after?.categories?.single()?.name)
                        assertEquals(listOf(row.copy(body = "New note", updatedMs = 2)), after?.notes)
                        phase("post-commit board complete")
                    } finally {
                        initial.cancelAndJoin()
                    }
                }
            } finally {
                phase("teardown begin")
                vault.close()
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                phase("teardown complete")
            }
        }

    private fun phase(label: String) {
        val status = Bundle().apply { putString("stream", "\nK91_PHASE $label\n") }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status)
    }

    companion object {
        private const val LIMIT_MS = 5_000L
    }
}
