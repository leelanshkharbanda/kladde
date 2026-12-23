package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class EditCopyPreconditionTest {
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
