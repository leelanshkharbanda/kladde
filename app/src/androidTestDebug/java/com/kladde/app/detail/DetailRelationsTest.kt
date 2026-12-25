package com.kladde.app.detail

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailRelationsTest {
    @Test
    fun visibleDetailRefreshesAfterRelatedWritesWithoutEditingTheEntry() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val entry =
                    EntryEntity(
                        id = "10000000-0000-0000-0000-000000000000",
                        body = "A quiet walk",
                        occurredMs = 0,
                        zoneId = "UTC",
                        offsetSec = 0,
                        localDay = "1970-01-01",
                        minute = 0,
                        createdMs = 0,
                        updatedMs = 0,
                    )
                db.entryDao().insert(entry)
                val updates = Channel<DetailEntry?>()
                val observing = launch { DetailRepository(db).observe(entry.id).collect { updates.send(it) } }
                try {
                    val initial = DetailEntry(entry, placeLabel = null, attachments = emptyList())
                    assertEquals(initial, withTimeout(5_000) { updates.receive() })

                    db.entryPlaceDao().upsert(EntryPlaceEntity(entry.id, 0, 0, label = "Park", source = "manual"))
                    val placed = initial.copy(placeLabel = "Park")
                    assertEquals(placed, withTimeout(5_000) { updates.receive() })

                    val media = db.mediaDao()
                    db.withTransaction {
                        media.insert(MediaEntity("a-photo", "image", "image/png", byteCount = 8, createdMs = 0))
                        media.insert(MediaEntity("z-photo", "image", "image/png", byteCount = 8, createdMs = 0))
                        media.insertEntryMedia(listOf(EntryMediaEntity(entry.id, 0, "z-photo"), EntryMediaEntity(entry.id, 1, "a-photo")))
                    }
                    val attached =
                        placed.copy(
                            attachments =
                                listOf(
                                    DetailAttachment("z-photo", "image"),
                                    DetailAttachment("a-photo", "image"),
                                ),
                        )
                    assertEquals(attached, withTimeout(5_000) { updates.receive() })

                    media.clearEntryMedia(entry.id)
                    assertEquals(placed, withTimeout(5_000) { updates.receive() })
                } finally {
                    observing.cancelAndJoin()
                }
            } finally {
                db.close()
            }
        }
}
