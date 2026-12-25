package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class EntryDeleteConfirmationTest {
    @Test
    fun editedEntryInvalidatesAConfirmationEvenWhenItsImpactCountsDoNotChange() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val repo = EntriesRepository(database)
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T23:59:00Z"), ZoneOffset.UTC)
                val root = post(1, "Original entry", moment)
                val reply = post(2, "Reply remains", moment, parent = root.id)
                val unrelated = post(3, "Unrelated entry", moment)
                listOf(root, reply, unrelated).forEach { database.entryDao().insert(it) }
                val affectedSlot = DraftSlot.Edit(root.id)
                val unrelatedSlot = DraftSlot.Edit(unrelated.id)
                val affectedDraft = checkNotNull(repo.begin(affectedSlot, moment))
                val unrelatedDraft = checkNotNull(repo.begin(unrelatedSlot, moment))
                val stale = checkNotNull(repo.deletionImpact(root.id))
                assertEquals(1, stale.survivingReplyCount)
                assertEquals(1, stale.affectedDraftCount)

                val edited = root.copy(body = "Entry changed after the prompt", revision = root.revision + 1, updatedMs = 2)
                database.entryDao().update(edited)

                assertEquals(DeleteResult.CONFIRM_AGAIN, repo.deleteConfirmed(stale))
                assertEquals(edited, repo.getEntry(root.id))
                assertEquals(reply, repo.getEntry(reply.id))
                assertEquals(unrelated, repo.getEntry(unrelated.id))
                assertEquals(affectedDraft, repo.recover(affectedSlot))
                assertEquals(unrelatedDraft, repo.recover(unrelatedSlot))

                val fresh = checkNotNull(repo.deletionImpact(root.id))
                assertEquals(stale.survivingReplyCount, fresh.survivingReplyCount)
                assertEquals(stale.affectedDraftCount, fresh.affectedDraftCount)
                assertEquals(stale.attachmentCount, fresh.attachmentCount)
                assertEquals(DeleteResult.DELETED, repo.deleteConfirmed(fresh))
                assertNull(repo.getEntry(root.id))
                assertNull(repo.recover(affectedSlot))
                assertEquals(reply.copy(parentId = null), repo.getEntry(reply.id))
                assertEquals(unrelated, repo.getEntry(unrelated.id))
                assertEquals(unrelatedDraft, repo.recover(unrelatedSlot))
            } finally {
                database.close()
            }
        }

    private fun post(
        n: Int,
        body: String,
        moment: EntryMoment,
        parent: String? = null,
    ) = EntryEntity(
        id = "00000000-0000-4000-8000-00000000000$n",
        body = body,
        occurredMs = moment.occurredMs,
        zoneId = moment.zoneId,
        offsetSec = moment.offsetSec,
        localDay = moment.localDay,
        minute = moment.minute,
        parentId = parent,
        createdMs = 1,
        updatedMs = 1,
    )
}
