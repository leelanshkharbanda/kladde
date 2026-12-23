package com.kladde.app.detail

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailStableIdTest {
    @Test
    fun missingAndDeletedIdsNeverResolveToAnotherEntryWithTheSameBody() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val target = sampleEntry()
                val other = target.copy(id = "10000000-0000-4000-8000-000000000002")
                val entries = db.entryDao()
                entries.insert(other)

                val updates = Channel<DetailEntry?>()
                val observing = launch { DetailRepository(db).observe(target.id).collect { updates.send(it) } }
                try {
                    assertNull(withTimeout(5_000) { updates.receive() })

                    entries.insert(target)
                    assertEquals(
                        DetailEntry(target, placeLabel = null, attachments = emptyList()),
                        withTimeout(5_000) { updates.receive() },
                    )

                    entries.deleteById(target.id)
                    assertNull(withTimeout(5_000) { updates.receive() })
                    assertEquals(other, entries.getById(other.id))
                } finally {
                    observing.cancelAndJoin()
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun confirmationAfterAnotherConfirmedDeletionReportsNotFound() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val target = sampleEntry()
                val other = target.copy(id = "10000000-0000-4000-8000-000000000002")
                db.entryDao().insert(target)
                db.entryDao().insert(other)
                val detail = DetailRepository(db)
                val entries = EntriesRepository(db)
                val opened = withTimeout(5_000) { detail.observe(target.id).first() }
                assertEquals(target.id, opened?.entry?.id)
                val pending = checkNotNull(entries.deletionImpact(target.id))

                val otherAction = EntriesRepository(db)
                assertEquals(
                    DeleteResult.DELETED,
                    otherAction.deleteConfirmed(checkNotNull(otherAction.deletionImpact(target.id))),
                )

                assertEquals(DeleteResult.NOT_FOUND, entries.deleteConfirmed(pending))
                assertNull(withTimeout(5_000) { detail.observe(target.id).first() })
                assertEquals(other, entries.getEntry(other.id))
            } finally {
                db.close()
            }
        }

    private fun sampleEntry() =
        EntryEntity(
            id = "10000000-0000-4000-8000-000000000001",
            body = "A familiar walk",
            occurredMs = 0,
            zoneId = "UTC",
            offsetSec = 0,
            localDay = "1970-01-01",
            minute = 0,
            createdMs = 0,
            updatedMs = 0,
        )
}
