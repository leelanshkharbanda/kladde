package com.kladde.app.entries

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EntriesDatabaseIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val yesterday = moment("2026-10-20T18:29:00Z")
    private val today = moment("2026-10-20T18:30:00Z")

    @Test
    fun replayAfterReopenDoesNotDuplicateAndLateAutosaveCannotRecreateOrReplaceDraft() =
        runBlocking {
            Fixture().use { fixture ->
                var db = fixture.open(VaultOpenMode.CREATE)
                var repo = EntriesRepository(db)
                val initial = checkNotNull(repo.begin(DraftSlot.New, yesterday))
                assertEquals(PublishResult.Empty, repo.publish(initial.stamp))
                val payload =
                    initial.payload.copy(
                        body = "☕😀 @ana #tea correction",
                        selection = TextSelection(8, 4),
                        mentions = listOf(DraftMention(DraftIdentity.Pending("ana"), TextSpan(4, 8))),
                        tags = listOf(DraftTag(DraftIdentity.Pending("tea"), false, listOf(TextSpan(9, 13)))),
                    )
                val saved = checkNotNull(repo.autosave(initial.stamp.id, 2, payload))
                assertNull(repo.autosave(initial.stamp.id, 1, initial.payload))
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("correction"))
                assertEquals(emptyList<String>(), db.peopleDao().getAllPeople().map { it.handle })
                fixture.assertNotPlaintext(payload.body)

                val closed = repo
                db = fixture.open(VaultOpenMode.EXISTING)
                assertTrue(runCatching { closed.recover(DraftSlot.New) }.isFailure)
                assertTrue(runCatching { closed.autosave(initial.stamp.id, 3, payload) }.isFailure)
                repo = EntriesRepository(db)
                assertEquals(saved, repo.recover(DraftSlot.New))
                val committed = PublishResult.Published(saved.stamp.id.value, "2026-10-20")
                val sends = List(2) { async { repo.publish(saved.stamp) } }.awaitAll()
                assertEquals(listOf(committed, committed), sends)

                db = fixture.open(VaultOpenMode.EXISTING)
                repo = EntriesRepository(db)
                assertEquals(committed, repo.publish(saved.stamp))
                assertNull(repo.autosave(saved.stamp.id, 3, payload.copy(body = payload.body + " late")))
                assertNull(repo.recover(DraftSlot.New))
                val next = checkNotNull(repo.begin(DraftSlot.New, today))
                assertNull(repo.autosave(saved.stamp.id, 4, payload))
                assertEquals(next, repo.recover(DraftSlot.New))
                assertEquals(1, db.entryDao().countAll())
                assertEquals(listOf(saved.stamp.id.value), db.searchDao().matchEntryIds("correction"))
                assertEquals(listOf("ana"), db.peopleDao().getAllPeople().map { it.handle })
                assertEquals(listOf("tea"), db.tagDao().getAllTags().map { it.name })
            }
        }

    @Test
    fun attachmentFailureRetainsDraftAndAnInjectedSqlFailureRollsBackEntryAndSearch() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val repo = EntriesRepository(db)
                val previous = saveNew(repo, yesterday, "committedcontrol")
                val previousRow = checkNotNull(repo.getEntry(previous.entryId))
                val initial = checkNotNull(repo.begin(DraftSlot.New, yesterday))
                val png = createPng()
                val first = db.media.importImage(MediaOwner.Draft(initial.stamp.id.value), png.inputStream(), 1, 1)
                val second = db.media.importImage(MediaOwner.Draft(initial.stamp.id.value), png.inputStream(), 1, 1)
                val imported = checkNotNull(repo.recover(DraftSlot.New))
                assertEquals(listOf(first.id, second.id), imported.stamp.mediaIds)
                val orderedIds = listOf(second.id, first.id)
                val attached = checkNotNull(repo.orderAttachments(imported.stamp, orderedIds))
                assertEquals(orderedIds, attached.stamp.mediaIds)
                assertEquals(PublishResult.DraftChanged, repo.publish(initial.stamp))
                assertNull(repo.orderAttachments(imported.stamp, imported.stamp.mediaIds))
                val mutableFile = File(fixture.mediaDir, second.id)
                val moved = File(fixture.mediaDir, "fixture-displaced")
                assertTrue(mutableFile.renameTo(moved))
                assertEquals(PublishResult.AttachmentUnavailable, repo.publish(attached.stamp))
                assertEquals(attached, repo.recover(DraftSlot.New))
                assertEquals(1, db.entryDao().countAll())
                assertEquals(previousRow, repo.getEntry(previous.entryId))
                assertTrue(moved.renameTo(mutableFile))

                val saved = checkNotNull(repo.autosave(initial.stamp.id, 1, initial.payload.copy(body = "rollbackneedle")))
                val writer = db.openHelper.writableDatabase
                writer.execSQL(
                    """CREATE TRIGGER fixture_reject_draft_removal BEFORE DELETE ON draft
                BEGIN SELECT RAISE(ABORT, 'synthetic rollback'); END""",
                )
                try {
                    val failure = runCatching { repo.publish(saved.stamp) }.exceptionOrNull()
                    assertTrue(failure?.message?.contains("synthetic rollback") == true)
                    assertEquals(saved, repo.recover(DraftSlot.New))
                    assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("rollbackneedle"))
                    assertEquals(1, db.entryDao().countAll())
                    assertEquals(previousRow, repo.getEntry(previous.entryId))
                    assertEquals(listOf(previous.entryId), db.searchDao().matchEntryIds("committedcontrol"))
                    assertEquals(emptyList<String>(), db.mediaDao().getEntryMedia(saved.stamp.id.value).map { it.mediaId })
                } finally {
                    writer.execSQL("DROP TRIGGER fixture_reject_draft_removal")
                }

                assertEquals(PublishResult.Published(saved.stamp.id.value, "2026-10-20"), repo.publish(saved.stamp))
                assertEquals(orderedIds, db.mediaDao().getEntryMedia(saved.stamp.id.value).map { it.mediaId })
                assertEquals(listOf(saved.stamp.id.value), db.searchDao().matchEntryIds("rollbackneedle"))
                assertNull(repo.recover(DraftSlot.New))
                val ready = db.media.openMedia(second.id) as MediaReadResult.Ready
                assertTrue(ready.stream.use { it.readBytes().contentEquals(png) })
            }
        }

    @Test
    fun equalTimestampsPageInIdOrderAndEditingAfterMidnightKeepsDayUntilExplicitMove() =
        runBlocking {
            Fixture().use { fixture ->
                var db = fixture.open(VaultOpenMode.CREATE)
                var repo = EntriesRepository(db)
                val a = saveNew(repo, yesterday, "alpha")
                val b = saveNew(repo, yesterday, "beta")
                val expected = listOf(a.entryId, b.entryId).sortedDescending()
                val first = repo.readPage(1).single()
                val second = repo.readPage(1, after = first).single()
                assertEquals(expected, listOf(first.id, second.id))
                assertEquals(expected.reversed(), db.entryDao().getDayEntries("2026-10-20").map { it.id })

                val slot = DraftSlot.Edit(a.entryId)
                val edit = checkNotNull(repo.begin(slot, today))
                assertEquals(yesterday, edit.payload.moment)
                val latest = checkNotNull(repo.autosave(edit.stamp.id, 1, edit.payload.copy(body = "edited", selection = TextSelection())))
                db.entryDao().setBookmark(a.entryId, 19, 19)
                db = fixture.open(VaultOpenMode.EXISTING)
                repo = EntriesRepository(db)
                assertEquals(latest, repo.recover(slot))
                assertEquals(PublishResult.Published(a.entryId, "2026-10-20"), repo.publish(latest.stamp))
                assertEquals(19L, repo.getEntry(a.entryId)?.bookmarkedMs)
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("alpha"))
                assertEquals(listOf(a.entryId), db.searchDao().matchEntryIds("edited"))

                val move = checkNotNull(repo.begin(slot, today))
                val moved = checkNotNull(repo.autosave(move.stamp.id, 1, move.payload.copy(moment = today)))
                assertEquals(PublishResult.Published(a.entryId, "2026-10-21"), repo.publish(moved.stamp))
                assertEquals(listOf(b.entryId), db.entryDao().getDayEntries("2026-10-20").map { it.id })
                assertEquals(listOf(a.entryId), db.entryDao().getDayEntries("2026-10-21").map { it.id })
            }
        }

    @Test
    fun confirmedRootDeletionDisclosesAffectedDraftsAndRetainsThePublishedReply() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val repo = EntriesRepository(db)
                val root = saveNew(repo, yesterday, "rootword")
                val slot = DraftSlot.Reply(root.entryId)
                val reply = checkNotNull(repo.begin(slot, today))
                val saved = checkNotNull(repo.autosave(reply.stamp.id, 1, reply.payload.copy(body = "survivorword")))
                val published = repo.publish(saved.stamp) as PublishResult.Published
                assertNull(repo.begin(DraftSlot.Reply(published.entryId), today))

                val firstConfirmation = checkNotNull(repo.deletionImpact(root.entryId))
                assertEquals(1, firstConfirmation.survivingReplyCount)
                assertEquals(0, firstConfirmation.affectedDraftCount)
                val replyDraft = checkNotNull(repo.begin(slot, today))
                val editDraft = checkNotNull(repo.begin(DraftSlot.Edit(root.entryId), today))
                assertEquals(DeleteResult.CONFIRM_AGAIN, repo.deleteConfirmed(firstConfirmation))
                val confirmed = checkNotNull(repo.deletionImpact(root.entryId))
                assertEquals(2, confirmed.affectedDraftCount)
                assertEquals(DeleteResult.DELETED, repo.deleteConfirmed(confirmed))
                assertNull(repo.autosave(replyDraft.stamp.id, 1, replyDraft.payload))
                assertNull(repo.autosave(editDraft.stamp.id, 1, editDraft.payload))
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("rootword"))
                assertEquals(listOf(published.entryId), db.searchDao().matchEntryIds("survivorword"))
                val survivor = checkNotNull(repo.getEntry(published.entryId))
                assertNull(survivor.parentId)
                assertEquals("2026-10-21", survivor.localDay)
                assertEquals(1, db.entryDao().countAll())
            }
        }

    @Test
    fun staleEditRetainsDraftAndDiscardOnlyClosesTheSelectedToken() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val repo = EntriesRepository(db)
                val entry = saveNew(repo, yesterday, "original")
                val slot = DraftSlot.Edit(entry.entryId)
                val first = checkNotNull(repo.begin(slot, today))
                val pending = checkNotNull(repo.autosave(first.stamp.id, 1, first.payload.copy(body = "pendinglonger")))
                val before = checkNotNull(repo.getEntry(entry.entryId))
                db.entryDao().update(before.copy(revision = 2))
                assertEquals(PublishResult.EditConflict(entry.entryId, 2), repo.publish(pending.stamp))
                assertEquals(pending, repo.recover(slot))
                assertEquals("original", repo.getEntry(entry.entryId)?.body)

                assertTrue(repo.discard(first.stamp.id))
                val replacement = checkNotNull(repo.begin(slot, today))
                assertNull(repo.autosave(first.stamp.id, 2, pending.payload))
                assertEquals(replacement, repo.recover(slot))
            }
        }

    private suspend fun saveNew(
        repo: EntriesRepository,
        moment: EntryMoment,
        body: String,
    ): PublishResult.Published {
        val new = checkNotNull(repo.begin(DraftSlot.New, moment))
        val draft = checkNotNull(repo.autosave(new.stamp.id, 1, new.payload.copy(body = body)))
        return repo.publish(draft.stamp) as PublishResult.Published
    }

    private fun moment(iso: String) = EntryMoment.fromInstant(Instant.parse(iso), zone)

    private fun createPng(): ByteArray =
        ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.GREEN)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

    private inner class Fixture : Closeable {
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var session: VaultSession? = null
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")

        suspend fun open(mode: VaultOpenMode): KladdeDatabase {
            session?.close()
            val fresh = VaultSession(generation, key).also { session = it }
            return KladdeDatabaseFactory.openForSession(context, fresh, mode)
        }

        fun assertNotPlaintext(marker: String) {
            val file = context.getDatabasePath(KladdeDatabase.fileNameForGeneration(generation))
            assertTrue(file.isFile)
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                val artifact = File(file.path + suffix)
                if (artifact.isFile) assertFalse(artifact.readText(Charsets.UTF_8).contains(marker))
            }
        }

        override fun close() {
            session?.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }
}
