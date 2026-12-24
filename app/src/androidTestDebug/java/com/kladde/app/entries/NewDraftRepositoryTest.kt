package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class NewDraftRepositoryTest {
    @Test
    fun cancelingPhotoPickerAfterReopenDoesNotBackdateTheNextEntry() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            val oldScope = CoroutineScope(coroutineContext + SupervisorJob())
            val reopenedScope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val entries = EntriesRepository(database)
                val zone = ZoneId.of("UTC")
                val pickMoment = EntryMoment.fromInstant(Instant.parse("2026-10-20T23:59:00Z"), zone)
                val writeMoment = EntryMoment.fromInstant(Instant.parse("2026-10-21T00:01:00Z"), zone)
                val composer = ComposerController(VaultComposerDrafts(entries), oldScope, moment = { pickMoment })
                withTimeout(5_000) { composer.state.first { it.editable } }
                val handoff = CompletableDeferred<Pair<DraftId, Boolean>>()
                composer.preparePicker { id ->
                    handoff.complete(id to composer.isNewPhotoPlaceholder(id))
                    true
                }
                val (id, placeholder) = withTimeout(5_000) { handoff.await() }
                assertTrue(placeholder)
                assertEquals(pickMoment, entries.recover(DraftSlot.New)?.payload?.moment)
                oldScope.cancel()

                val reopened = ComposerController(VaultComposerDrafts(entries), reopenedScope, moment = { writeMoment })
                withTimeout(5_000) { reopened.cancelPhotoPlaceholder(id).join() }
                assertNull(entries.recover(DraftSlot.New))

                reopened.edit(ComposerText.at("After midnight", 14, 14), reopened.state.value.editorEpoch)
                withTimeout(5_000) { reopened.state.first { it.draftId != null } }
                val newDraft = checkNotNull(entries.recover(DraftSlot.New))
                assertEquals("2026-10-21", newDraft.payload.moment.localDay)
                assertEquals("After midnight", newDraft.payload.body)
                assertNotEquals(id, newDraft.stamp.id)
            } finally {
                oldScope.cancel()
                reopenedScope.cancel()
                database.close()
            }
        }

    @Test
    fun cleanupLeavesADraftWithTextOrWithOnlyAnAttachmentIntact() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val entries = EntriesRepository(database)
                val first = checkNotNull(entries.begin(DraftSlot.New))
                val saved =
                    checkNotNull(
                        entries.autosave(
                            first.stamp.id,
                            1,
                            first.payload.copy(body = "Keep this thought.", selection = TextSelection(7, 3)),
                        ),
                    )
                assertFalse(entries.discardUnusedPhotoDraft(first.stamp.id))
                assertEquals(saved, entries.recover(DraftSlot.New))
                assertTrue(entries.discard(first.stamp.id))

                val photoOnly = checkNotNull(entries.begin(DraftSlot.New))
                val photo = MediaEntity("photo-only-fixture", "image", "image/png", byteCount = 8, createdMs = 1)
                database.mediaDao().insert(photo)
                database.draftDao().insertDraftMedia(listOf(DraftMediaEntity(photoOnly.stamp.id.value, 0, photo.id)))
                assertFalse(entries.discardUnusedPhotoDraft(photoOnly.stamp.id))
                assertEquals(
                    photoOnly.copy(stamp = photoOnly.stamp.copy(mediaIds = listOf(photo.id))),
                    entries.recover(DraftSlot.New),
                )
            } finally {
                database.close()
            }
        }

    @Test
    fun discardingNewDraftRejectsOutOfOrderAndPostDiscardAutosaves() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:29:00Z"), ZoneId.of("Asia/Kolkata"))
                val repo = EntriesRepository(db)
                val draft = checkNotNull(repo.begin(DraftSlot.New, moment))
                val payload = draft.payload.copy(body = "Revised draft", selection = TextSelection(13, 7))
                val saved = JournalDraft(draft.stamp.copy(revision = 2), payload)
                assertEquals(saved, repo.autosave(draft.stamp.id, 2, payload))
                assertNull(repo.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Older draft")))

                val reopened = EntriesRepository(db)
                assertEquals(saved, reopened.recover(DraftSlot.New))
                assertTrue(reopened.discard(draft.stamp.id))
                assertNull(reopened.recover(DraftSlot.New))

                val next = checkNotNull(reopened.begin(DraftSlot.New, moment))
                assertNotEquals(draft.stamp.id, next.stamp.id)
                assertNull(repo.autosave(draft.stamp.id, 3, payload))
                assertEquals(next, reopened.recover(DraftSlot.New))
                assertTrue(reopened.readPage(1).isEmpty())
            } finally {
                db.close()
            }
        }
}
