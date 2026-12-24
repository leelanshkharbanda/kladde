package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.PlaceSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class EditCopyPreconditionTest {
    @Test
    fun pristineEditDisposalChecksExactOriginalPayloadAndOrderedMediaAtomically() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val repo = EntriesRepository(db) { 50 }
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T13:40:00Z"), ZoneOffset.UTC)
                val original =
                    EntryEntity(
                        "original",
                        "Original entry",
                        moment.occurredMs,
                        moment.zoneId,
                        moment.offsetSec,
                        moment.localDay,
                        moment.minute,
                        mood = 4,
                        revision = 3,
                        createdMs = 1,
                        updatedMs = 2,
                    )
                db.entryDao().insert(original)
                val mediaIds = listOf("photo-one", "photo-two")
                val links =
                    mediaIds.mapIndexed { position, id ->
                        db.mediaDao().insert(MediaEntity(id, "image", "image/png", byteCount = 8, createdMs = 1))
                        EntryMediaEntity(original.id, position, id)
                    }
                db.mediaDao().insertEntryMedia(links)
                val slot = DraftSlot.Edit(original.id)
                val new = checkNotNull(repo.begin(DraftSlot.New, moment))

                val pristine = checkNotNull(repo.beginFreshEdit(slot, moment))
                assertNull(repo.beginFreshEdit(slot, moment))
                assertFalse(repo.discardPristineEdit(DraftSlot.Edit("different"), pristine.stamp))
                assertTrue(repo.discardPristineEdit(slot, pristine.stamp))
                assertNull(repo.recover(slot))
                assertEquals(original, repo.getEntry(original.id))
                assertEquals(links, db.mediaDao().getEntryMedia(original.id))

                val variants: List<(DraftPayload) -> DraftPayload> =
                    listOf(
                        { it.copy(body = "Longer original entry") },
                        { it.copy(selection = TextSelection(1, 1)) },
                        { it.copy(mood = 2) },
                        { it.copy(tags = listOf(DraftTag(DraftIdentity.Pending("tea"), picked = true))) },
                        { it.copy(moment = EntryMoment.fromInstant(Instant.parse("2026-10-22T13:40:00Z"), ZoneOffset.UTC)) },
                        { it.copy(place = DraftPlace(null, null, PlaceSource.MANUAL.code, label = "Library"), manualPlace = true) },
                    )
                for (modify in variants) {
                    val draft = checkNotNull(repo.beginFreshEdit(slot, moment))
                    val changed = modify(draft.payload)
                    val row = checkNotNull(db.draftDao().getById(draft.stamp.id.value))
                    db.draftDao().update(row.copy(payload = Json.encodeToString(DraftPayload.serializer(), changed)))
                    assertFalse(repo.discardPristineEdit(slot, draft.stamp))
                    assertEquals(changed, repo.recover(slot)?.payload)
                    assertTrue(repo.discard(draft.stamp.id))
                }

                val edited = checkNotNull(repo.beginFreshEdit(slot, moment))
                val restored = checkNotNull(repo.autosave(edited.stamp.id, 1, edited.payload))
                assertFalse(repo.discardPristineEdit(slot, restored.stamp))
                assertEquals(restored, repo.recover(slot))
                assertTrue(repo.discard(edited.stamp.id))
                val attached = checkNotNull(repo.beginFreshEdit(slot, moment))
                val reordered = checkNotNull(repo.orderAttachments(attached.stamp, mediaIds.reversed()))
                assertFalse(repo.discardPristineEdit(slot, attached.stamp))
                assertFalse(repo.discardPristineEdit(slot, reordered.stamp))
                assertEquals(reordered, repo.recover(slot))
                assertTrue(repo.discard(attached.stamp.id))

                val stale = checkNotNull(repo.beginFreshEdit(slot, moment))
                val changedOriginal = original.copy(revision = 4)
                db.entryDao().update(changedOriginal)
                assertFalse(repo.discardPristineEdit(slot, stale.stamp))
                assertEquals(stale, repo.recover(slot))
                assertEquals(changedOriginal, repo.getEntry(original.id))
                assertEquals(links, db.mediaDao().getEntryMedia(original.id))
                assertEquals(new, repo.recover(DraftSlot.New))
            } finally {
                db.close()
            }
        }

    @Test
    fun explicitCopyRejectsWrongSlotStaleRevisionAndDiscardedDraft() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val repo = EntriesRepository(db) { 50 }
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T13:40:00Z"), ZoneOffset.UTC)
                val original =
                    EntryEntity(
                        id = "10000000-0000-0000-0000-000000000000",
                        body = "Original entry",
                        occurredMs = moment.occurredMs,
                        zoneId = moment.zoneId,
                        offsetSec = moment.offsetSec,
                        localDay = moment.localDay,
                        minute = moment.minute,
                        mood = 4,
                        bookmarkedMs = 5,
                        revision = 3,
                        createdMs = 1,
                        updatedMs = 2,
                    )
                db.entryDao().insert(original)

                val new = checkNotNull(repo.begin(DraftSlot.New, moment))
                val newDraft = checkNotNull(repo.autosave(new.stamp.id, 1, new.payload.copy(body = "Unpublished new draft")))
                assertEquals(PublishResult.DraftClosed, repo.publishEditAsNew(newDraft.stamp))
                assertEquals(newDraft, repo.recover(DraftSlot.New))

                val slot = DraftSlot.Edit(original.id)
                val opened = checkNotNull(repo.begin(slot, moment))
                val firstBody = "First edit"
                val stale =
                    checkNotNull(
                        repo.autosave(
                            opened.stamp.id,
                            1,
                            opened.payload.copy(
                                body = firstBody,
                                selection = TextSelection(firstBody.length, firstBody.length),
                            ),
                        ),
                    )
                val secondBody = "Second edit"
                val current =
                    checkNotNull(
                        repo.autosave(
                            stale.stamp.id,
                            2,
                            stale.payload.copy(
                                body = secondBody,
                                selection = TextSelection(secondBody.length, secondBody.length),
                            ),
                        ),
                    )
                assertEquals(PublishResult.DraftChanged, repo.publishEditAsNew(stale.stamp))
                assertEquals(PublishResult.DraftChanged, repo.publish(stale.stamp))
                assertEquals(current, repo.recover(slot))

                assertTrue(repo.discard(current.stamp.id))
                val reopened = checkNotNull(repo.begin(slot, moment))
                assertNotEquals(current.stamp.id, reopened.stamp.id)
                assertEquals(PublishResult.DraftClosed, repo.publishEditAsNew(current.stamp))
                assertEquals(reopened, repo.recover(slot))
                assertEquals(newDraft, repo.recover(DraftSlot.New))
                assertEquals(listOf(original), repo.readPage(10))
            } finally {
                db.close()
            }
        }
}
