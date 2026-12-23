package com.kladde.app.people

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class PeopleReadSnapshotTest {
    @Test
    fun observersReturnTheCommittedDirectoryAndProfileWhileAnIndependentWriterIsHeld() =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("audit60PeopleObserver") == "disposable")
            val context = ApplicationProvider.getApplicationContext<Context>()
            assertEquals("com.kladde.app.debug", context.packageName)
            assertEquals(37, Build.VERSION.SDK_INT)
            assertEquals("ranchu", Build.HARDWARE)
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val vault = VaultSession(generation, key)
            try {
                val db = withTimeout(LIMIT_MS) { KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE) }
                val people = PeopleRepository(db, clockMs = { 1L })
                val subject = (people.create("mentor", "Pat before commit") as PersonWriteResult.Saved).personId
                val separate = (people.create("separate", "Independent person") as PersonWriteResult.Saved).personId
                val pat = checkNotNull(people.getPerson(subject))
                val independent = checkNotNull(people.getPerson(separate))
                val first = entry("earlier", "Coffee with @mentor", "2026-10-20")
                val second = entry("later", "A second talk with @mentor", "2026-10-21")
                val unrelated = entry("unrelated", "Unrelated before commit", "2026-10-21")
                for (row in listOf(first, second, unrelated)) db.entryDao().insert(row)
                db.peopleDao().insertMentions(listOf(MentionEntity(first.id, first.body.indexOf('@'), first.body.length, subject)))

                val beforeDirectory = listOf(PersonDirectoryRow(independent, 0), PersonDirectoryRow(pat, 1))
                val beforeProfile = PersonProfile(pat, listOf(PersonActivity(first.localDay, 1)))
                val firstItem = PersonHistoryEntry(first.id, first.localDay, first.minute, first.mood)
                val secondItem = PersonHistoryEntry(second.id, second.localDay, second.minute, second.mood)
                val afterPat = pat.copy(displayName = "Pat after commit", updatedMs = 2L)
                val afterDirectory = listOf(PersonDirectoryRow(independent, 0), PersonDirectoryRow(afterPat, 2))
                val afterProfile =
                    PersonProfile(
                        afterPat,
                        listOf(PersonActivity(second.localDay, 1), PersonActivity(first.localDay, 1)),
                    )

                coroutineScope {
                    val directories = Channel<List<PersonDirectoryRow>>(Channel.CONFLATED)
                    val profiles = Channel<PersonProfile?>(Channel.CONFLATED)
                    val histories = Channel<List<PersonHistoryEntry>>(Channel.CONFLATED)
                    val directoryWatch = launch { people.observeDirectory().collect { directories.send(it) } }
                    val profileWatch = launch { people.observeProfile(subject).collect { profiles.send(it) } }
                    val historyWatch = launch { people.observeHistory(subject, day = null).collect { histories.send(it) } }
                    try {
                        withTimeout(LIMIT_MS) {
                            assertEquals(beforeDirectory, directories.receive())
                            assertEquals(beforeProfile, profiles.receive())
                            assertEquals(listOf(firstItem), histories.receive())
                        }
                        val held = CompletableDeferred<Unit>()
                        val committed = CompletableDeferred<Unit>()
                        val holding = AtomicBoolean(false)
                        val release = CountDownLatch(1)
                        val writer =
                            Thread({
                                try {
                                    val sqlite = db.openHelper.writableDatabase
                                    sqlite.beginTransactionNonExclusive()
                                    try {
                                        sqlite.execSQL(
                                            "UPDATE entry SET body=? WHERE id=?",
                                            arrayOf("Unrelated after commit", unrelated.id),
                                        )
                                        holding.set(true)
                                        held.complete(Unit)
                                        check(release.await(LIMIT_MS, TimeUnit.MILLISECONDS)) { "Held-writer read did not complete" }

                                        sqlite.execSQL(
                                            "UPDATE person SET display_name=?, updated_ms=? WHERE id=?",
                                            arrayOf<Any?>(afterPat.displayName, afterPat.updatedMs, afterPat.id),
                                        )
                                        sqlite.execSQL(
                                            "INSERT INTO mention (entry_id, start_u16, end_u16, person_id) VALUES (?, ?, ?, ?)",
                                            arrayOf<Any?>(second.id, second.body.indexOf('@'), second.body.length, subject),
                                        )
                                        sqlite.setTransactionSuccessful()
                                    } finally {
                                        holding.set(false)
                                        sqlite.endTransaction()
                                    }
                                    db.invalidationTracker.refreshAsync()
                                    committed.complete(Unit)
                                } catch (failure: Throwable) {
                                    held.completeExceptionally(failure)
                                    committed.completeExceptionally(failure)
                                }
                            }, "synthetic-people-writer")
                        writer.start()
                        try {
                            withTimeout(LIMIT_MS) { held.await() }
                            report("writer-held")
                            withTimeout(LIMIT_MS) {
                                val directory = async { people.observeDirectory().first() }
                                val profile = async { people.observeProfile(subject).first() }
                                val history = async { people.observeHistory(subject, day = null).first() }
                                val bodies =
                                    async {
                                        people.observeHistoryBodies(subject, day = null, listOf(first.id, second.id)).first()
                                    }
                                assertEquals(beforeDirectory, directory.await())
                                assertEquals(beforeProfile, profile.await())
                                assertEquals(listOf(firstItem), history.await())
                                assertEquals(mapOf(first.id to first.body), bodies.await())
                            }
                            assertTrue("Both readers must return before the writer is released", holding.get())
                            assertFalse(committed.isCompleted)
                            report("original-directory-and-profile-before-release")
                        } finally {
                            release.countDown()
                            writer.join(LIMIT_MS)
                            if (writer.isAlive) {
                                writer.interrupt()
                                writer.join(LIMIT_MS)
                            }
                            check(!writer.isAlive) { "Synthetic writer did not stop" }
                        }
                        withTimeout(LIMIT_MS) {
                            committed.await()
                            assertEquals(afterDirectory, directories.receive())
                            assertEquals(afterProfile, profiles.receive())
                            assertEquals(listOf(secondItem, firstItem), histories.receive())
                            assertEquals(
                                mapOf(second.id to second.body),
                                people.observeHistoryBodies(subject, day = null, listOf(second.id)).first(),
                            )
                            assertEquals("Unrelated after commit", db.entryDao().getById(unrelated.id)?.body)
                        }
                        report("refreshed-directory-and-profile-after-commit")
                    } finally {
                        directoryWatch.cancelAndJoin()
                        profileWatch.cancelAndJoin()
                        historyWatch.cancelAndJoin()
                    }
                }
            } finally {
                vault.close()
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            }
        }

    private fun entry(
        id: String,
        body: String,
        day: String,
    ): EntryEntity {
        val at = Instant.parse("${day}T08:00:00Z").toEpochMilli()
        return EntryEntity(id, body, at, "UTC", 0, day, 480, createdMs = at, updatedMs = at)
    }

    private fun report(phase: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "\nAUDIT60_PEOPLE_OBSERVER phase=$phase\n")
            },
        )
    }

    private companion object {
        const val LIMIT_MS = 5_000L
    }
}
