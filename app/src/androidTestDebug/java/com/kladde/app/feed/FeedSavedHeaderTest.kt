package com.kladde.app.feed

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class FeedSavedHeaderTest {
    @Test
    fun savedDayHeaderKeepsItsOffsetWhenANewerPhotoOnlyPostSurvivesTheOldAnchor() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val feed = FeedRepository(database, pageSize = 1)
                val previous = entry("prior-mood", "2026-11-01T03:50:00Z", mood = 4)
                val removed = entry("removed", "2026-11-01T05:30:00Z", body = "Synthetic original")
                val photoOnly = entry("photo-only", "2026-11-02T04:40:00Z")
                val dao = database.entryDao()
                listOf(previous, removed).forEach { dao.insert(it) }
                val anchor = checkNotNull(feed.jump(removed.localDay)?.anchor).copy(offset = 17)

                dao.insert(photoOnly)
                database.mediaDao().insert(MediaEntity("photo", "image", "image/png", 8, 1, 1, createdMs = 1))
                database.mediaDao().insertEntryMedia(listOf(EntryMediaEntity(photoOnly.id, 0, "photo")))
                dao.deleteById(removed.id)

                assertEquals("2026-10-31", previous.localDay)
                assertEquals("2026-11-01", photoOnly.localDay)
                assertEquals(removed.localDay, photoOnly.localDay)
                assertEquals(-14_400, removed.offsetSec)
                assertEquals(-18_000, photoOnly.offsetSec)

                val restored = feed.read(anchor)
                assertEquals(listOf(photoOnly.id, previous.id), restored.window.rows.map { it.id })
                assertEquals(FeedDaySummary(photoOnly.localDay, 1, 1), restored.window.days.getValue(photoOnly.localDay))
                assertEquals(FeedDaySummary(previous.localDay, 1, 0), restored.window.days.getValue(previous.localDay))
                assertEquals(FeedAnchor(photoOnly.feedCursor, offset = 17, atHeader = true), restored.anchor)
                assertEquals(
                    FeedAnchor(previous.feedCursor, offset = 17),
                    feed.read(anchor.copy(atHeader = false)).anchor,
                )
            } finally {
                database.close()
            }
        }

    private fun entry(
        id: String,
        instant: String,
        body: String = "",
        mood: Int? = null,
    ): EntryEntity {
        val saved = Instant.parse(instant).atZone(ZoneId.of("America/New_York"))
        return EntryEntity(
            id,
            body,
            saved.toInstant().toEpochMilli(),
            saved.zone.id,
            saved.offset.totalSeconds,
            saved.toLocalDate().toString(),
            saved.hour * 60 + saved.minute,
            mood = mood,
            createdMs = 1,
            updatedMs = 1,
        )
    }
}
