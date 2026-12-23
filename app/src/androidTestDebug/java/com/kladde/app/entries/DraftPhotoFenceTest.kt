package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class DraftPhotoFenceTest {
    @Test
    fun photoMustBelongToTheCurrentVersionOfItsOwnDraft() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val entries = EntriesRepository(db)
                val moment = EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC)
                val root =
                    EntryEntity(
                        "saved-root",
                        "Saved example",
                        0L,
                        "Z",
                        0,
                        "1970-01-01",
                        0,
                        createdMs = 1,
                        updatedMs = 1,
                    )
                db.entryDao().insert(root)
                val draft = requireNotNull(entries.begin(DraftSlot.New, moment))
                val reply = requireNotNull(entries.begin(DraftSlot.Reply(root.id), moment))
                val photo = MediaEntity("photo-a", "image", "image/png", byteCount = 8, createdMs = 1)
                val peer = photo.copy(id = "photo-b")
                val audio = photo.copy(id = "audio", kind = "audio", mime = "audio/mp4")
                listOf(photo, peer, audio).forEach { db.mediaDao().insert(it) }
                db.draftDao().insertDraftMedia(
                    listOf(
                        DraftMediaEntity(draft.stamp.id.value, 0, photo.id),
                        DraftMediaEntity(draft.stamp.id.value, 1, audio.id),
                        DraftMediaEntity(reply.stamp.id.value, 0, peer.id),
                    ),
                )

                val current = requireNotNull(entries.recover(DraftSlot.New))
                val currentReply = requireNotNull(entries.recover(DraftSlot.Reply(root.id)))
                assertTrue(entries.hasDraft(current.stamp.id))
                assertTrue(entries.isCurrentDraftPhoto(current.stamp, photo.id))
                assertTrue(entries.isCurrentDraftPhoto(currentReply.stamp, peer.id))
                assertFalse(entries.isCurrentDraftPhoto(current.stamp, audio.id))
                assertFalse(entries.isCurrentDraftPhoto(current.stamp.copy(mediaIds = listOf(peer.id)), peer.id))

                val saved = requireNotNull(entries.autosave(current.stamp.id, 1, current.payload))
                assertFalse(entries.isCurrentDraftPhoto(current.stamp, photo.id))
                assertTrue(entries.isCurrentDraftPhoto(saved.stamp, photo.id))
                assertTrue(entries.discard(saved.stamp.id))
                assertFalse(entries.hasDraft(saved.stamp.id))
                assertFalse(entries.isCurrentDraftPhoto(saved.stamp, photo.id))
                assertTrue(entries.isCurrentDraftPhoto(currentReply.stamp, peer.id))
            } finally {
                db.close()
            }
        }
}
