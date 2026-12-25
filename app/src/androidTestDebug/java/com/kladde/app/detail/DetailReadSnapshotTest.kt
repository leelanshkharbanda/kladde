package com.kladde.app.detail

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.MentionEntity
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class DetailReadSnapshotTest {
    @Test fun detailReadsCommittedBodyMentionsAndAttachmentsBeforeWriterReleaseAndRefreshesAfterCommit() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            assumeTrue(InstrumentationRegistry.getArguments().getString("audit60DetailObserver") == "disposable")
            assertEquals("com.kladde.app.debug", instrumentation.targetContext.packageName)
            assertEquals(37, Build.VERSION.SDK_INT)
            assertEquals("ranchu", Build.HARDWARE)
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = withTimeout(LIMIT_MS) { fixture.open(VaultOpenMode.CREATE) }
                val repository = DetailRepository(db, fixture.session)
                val people = PeopleRepository(db, clockMs = { 1L })
                val pat = (people.create("pat", "Pat Before") as PersonWriteResult.Saved).personId
                val river = (people.create("river", "River After") as PersonWriteResult.Saved).personId
                val entry =
                    EntryEntity(
                        "target",
                        "Saved with @pat",
                        0,
                        "UTC",
                        0,
                        "1970-01-01",
                        0,
                        createdMs = 0,
                        updatedMs = 0,
                    )
                val unrelated = entry.copy(id = "unrelated", body = "Other entry before commit")
                val revised = entry.copy(body = "Revised with @river", revision = 2, updatedMs = 2)
                db.entryDao().insert(entry)
                db.entryDao().insert(unrelated)
                db.peopleDao().insertMentions(listOf(MentionEntity(entry.id, entry.body.indexOf('@'), entry.body.length, pat)))
                val media = db.mediaDao()
                val photo = MediaEntity("photo", "image", "image/png", 8, 1, 1, createdMs = 1)
                val voice = MediaEntity("voice", "audio", "audio/wav", 64, durationMs = 500, createdMs = 1)
                media.insert(photo)
                media.insert(voice)
                media.insertEntryMedia(listOf(EntryMediaEntity(entry.id, 1, voice.id), EntryMediaEntity(entry.id, 0, photo.id)))
                val ordered = listOf(DetailAttachment(photo.id, "image"), DetailAttachment(voice.id, "audio", 500))
                val before = DetailEntry(entry, null, ordered, listOf(DetailMention(pat, "Pat Before")))
                val after = DetailEntry(revised, null, ordered.reversed(), listOf(DetailMention(river, "River After")))

                val emitted = Channel<DetailEntry?>(Channel.CONFLATED)
                val subscription = launch { repository.observe(entry.id).collect { emitted.send(it) } }
                try {
                    withTimeout(LIMIT_MS) { assertEquals(before, emitted.receive()) }
                    val held = CompletableDeferred<Unit>()
                    val committed = CompletableDeferred<Unit>()
                    val release = CountDownLatch(1)
                    val writer =
                        Thread({
                            try {
                                val sql = db.openHelper.writableDatabase
                                sql.query("PRAGMA journal_mode").use { cursor ->
                                    check(cursor.moveToFirst() && cursor.getString(0).equals("wal", ignoreCase = true))
                                }
                                sql.beginTransactionNonExclusive()
                                try {
                                    sql.execSQL("UPDATE entry SET body=? WHERE id=?", arrayOf("Other entry after commit", unrelated.id))
                                    held.complete(Unit)
                                    check(release.await(LIMIT_MS, TimeUnit.MILLISECONDS)) {
                                        "Detail read did not complete while writer held"
                                    }
                                    sql.execSQL(
                                        "UPDATE entry SET body=?, revision=?, updated_ms=? WHERE id=?",
                                        arrayOf<Any?>(revised.body, revised.revision, revised.updatedMs, entry.id),
                                    )
                                    sql.execSQL("DELETE FROM mention WHERE entry_id=?", arrayOf(entry.id))
                                    sql.execSQL(
                                        "INSERT INTO mention (entry_id, start_u16, end_u16, person_id) VALUES (?, ?, ?, ?)",
                                        arrayOf<Any?>(entry.id, revised.body.indexOf('@'), revised.body.length, river),
                                    )
                                    sql.execSQL("DELETE FROM entry_media WHERE entry_id=?", arrayOf(entry.id))
                                    sql.execSQL(
                                        "INSERT INTO entry_media (entry_id, position, media_id) VALUES (?, 0, ?), (?, 1, ?)",
                                        arrayOf<Any?>(entry.id, voice.id, entry.id, photo.id),
                                    )
                                    sql.setTransactionSuccessful()
                                } finally {
                                    sql.endTransaction()
                                }
                                db.invalidationTracker.refreshAsync()
                                committed.complete(Unit)
                            } catch (failure: Throwable) {
                                held.completeExceptionally(failure)
                                committed.completeExceptionally(failure)
                            }
                        }, "synthetic-detail-writer")
                    writer.start()
                    try {
                        withTimeout(LIMIT_MS) { held.await() }
                        report("writer-held")
                        withTimeout(LIMIT_MS) { assertEquals(before, repository.observe(entry.id).first()) }
                        assertFalse("Fresh Detail read must finish before writer release or timeout", committed.isCompleted)
                        report("full-committed-detail-before-release")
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
                        assertEquals(after, emitted.receive())
                        assertEquals("Other entry after commit", db.entryDao().getById(unrelated.id)?.body)
                    }
                    report("detail-refreshed-after-commit")
                } finally {
                    subscription.cancelAndJoin()
                }
            }
        }

    private fun report(phase: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "\nAUDIT60_DETAIL_OBSERVER phase=$phase\n")
            },
        )
    }

    private companion object {
        const val LIMIT_MS = 5_000L
    }
}
