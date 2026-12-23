package com.kladde.app.feed

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class FeedReadModelTest {
    @Test
    fun pageTiesAndMidnightUseSavedDaysAndCountOnlyPublishedPhotos() =
        runBlocking {
            withDatabase { database ->
                val feed = FeedRepository(database, pageSize = 2)
                val prior = listOf("d", "e", "f")
                val today = listOf("a", "b", "c")
                prior.forEach { database.entryDao().insert(entry(it, "2026-12-18T18:29:00Z")) }
                today.forEach { database.entryDao().insert(entry(it, "2026-12-18T18:30:00Z")) }
                database.mediaDao().insert(MediaEntity("photo", "image", "image/png", 8, 1, 1, createdMs = 1))
                database.mediaDao().insert(MediaEntity("audio", "audio", "audio/mp4", 8, createdMs = 1))
                database.mediaDao().insert(MediaEntity("draft-photo", "image", "image/png", 8, 1, 1, createdMs = 1))
                database.mediaDao().insertEntryMedia(
                    listOf(EntryMediaEntity("a", 0, "photo"), EntryMediaEntity("a", 1, "audio")),
                )
                database.draftDao().upsert(DraftEntity("draft", "new", payloadVersion = 1, payload = "{}", revision = 0, updatedMs = 1))
                database.draftDao().insertDraftMedia(listOf(DraftMediaEntity("draft", 0, "draft-photo")))

                val first = feed.read(null).window
                assertEquals(listOf("c", "b"), first.rows.map { it.id })
                assertEquals(FeedDaySummary("2026-12-19", 3, 1), first.days.getValue("2026-12-19"))
                val full = olderPages(feed, first)
                assertFalse(full.hasOlder)
                assertEquals(listOf("c", "b", "a", "f", "e", "d"), full.rows.map { it.id })
                assertEquals(listOf("2026-12-19", "2026-12-18"), full.rows.map { it.localDay }.distinct())

                database.entryDao().insert(entry("after", "2026-12-18T18:31:00Z"))
                val refreshed = olderPages(feed, feed.read(null).window)
                assertFalse(refreshed.hasOlder)
                assertEquals(listOf("after", "c", "b", "a", "f", "e", "d"), refreshed.rows.map { it.id })
                assertEquals(FeedDaySummary("2026-12-19", 4, 1), refreshed.days.getValue("2026-12-19"))
            }
        }

    @Test
    fun removingAnchorsOnlyRowDropsHeaderAndKeepsNeighborOffset() =
        runBlocking {
            withDatabase { database ->
                val feed = FeedRepository(database, pageSize = 1)
                val newest = entry("newest", "2026-12-18T18:30:00Z")
                val removed = entry("removed", "2026-12-18T18:29:00Z")
                val older = entry("older", "2026-12-17T18:29:00Z")
                val oldest = entry("oldest", "2026-12-16T18:29:00Z")
                listOf(newest, removed, older, oldest).forEach { database.entryDao().insert(it) }

                val anchor = checkNotNull(feed.jump(removed.localDay)?.anchor).copy(offset = 16)
                assertTrue(anchor.atHeader)
                database.entryDao().deleteById(removed.id)

                val restored = feed.read(anchor)
                assertEquals(FeedAnchor(older.feedCursor, offset = 16), restored.anchor)
                assertEquals(listOf("newest", "older", "oldest"), restored.window.rows.map { it.id })
                assertEquals(listOf(newest.localDay, older.localDay, oldest.localDay), feed.days())
                assertFalse(removed.localDay in restored.window.days)
                assertNull(feed.jump(removed.localDay))
            }
        }

    @Test
    fun returningToThirdPageKeepsTheAnchorAcrossInsertAndEqualTimeDeletion() =
        runBlocking {
            withDatabase { database ->
                val feed = FeedRepository(database, pageSize = 2)
                val entries = database.entryDao()
                val tiedTime = "2026-12-18T18:30:00Z"
                val previousDay = entry("a", "2026-12-18T18:29:00Z")
                entries.insert(previousDay)
                listOf("e", "c", "g", "b", "h", "d", "f").forEach { entries.insert(entry(it, tiedTime)) }

                val first = feed.read(null).window
                val second = feed.extend(first, FeedDirection.Older)
                val third = feed.extend(second, FeedDirection.Older)
                assertEquals(listOf("h", "g", "f", "e", "d", "c"), third.rows.map { it.id })
                assertTrue(third.hasOlder)
                val anchor = FeedAnchor(third.rows.single { it.id == "d" }.feedCursor, offset = 27)

                entries.insert(entry("new-post", "2026-12-18T18:31:00Z"))
                val returned = feed.read(anchor)
                assertEquals(anchor, returned.anchor)
                assertEquals(listOf("f", "e", "d", "c", "b"), returned.window.rows.map { it.id })
                assertTrue(returned.window.hasNewer)
                assertTrue(returned.window.hasOlder)
                val onePageBack = feed.extend(returned.window, FeedDirection.Newer)
                assertTrue(onePageBack.hasNewer)
                val newest = feed.extend(onePageBack, FeedDirection.Newer)
                val all = feed.extend(newest, FeedDirection.Older)
                assertEquals(listOf("new-post", "h", "g", "f", "e", "d", "c", "b", "a"), all.rows.map { it.id })
                assertFalse(all.hasNewer)
                assertFalse(all.hasOlder)

                entries.deleteById("d")
                entries.deleteById(previousDay.id)
                val restored = feed.read(anchor)
                val next = entry("c", tiedTime)
                assertEquals(FeedAnchor(next.feedCursor, offset = 27), restored.anchor)
                assertFalse(restored.window.hasOlder)
                val restoredFirst = feed.extend(restored.window, FeedDirection.Newer)
                assertTrue(restoredFirst.hasNewer)
                val restoredSecond = feed.extend(restoredFirst, FeedDirection.Newer)
                assertEquals(listOf("new-post", "h", "g", "f", "e", "c", "b"), restoredSecond.rows.map { it.id })
                assertFalse(restoredSecond.hasNewer)
                assertEquals(mapOf(next.localDay to FeedDaySummary(next.localDay, 7, 0)), restoredSecond.days)
                assertEquals(listOf(next.localDay), feed.days())
            }
        }

    @Test
    fun dismissedJumpKeepsTheFeedAndDoesNotCloseTheNewPicker() =
        runBlocking {
            withDatabase { database ->
                val newest = entry("newest", "2026-12-18T18:30:00Z")
                val older = entry("older", "2026-12-18T18:29:00Z")
                database.entryDao().insert(newest)
                database.entryDao().insert(older)
                val controller = FeedController(FeedRepository(database))
                controller.load(FeedRequest.Refresh) { null }
                val originalFeed = controller.state.value
                controller.openPicker()

                val transactionHeld = CompletableDeferred<Unit>()
                val finishTransaction = CompletableDeferred<Unit>()
                val transaction =
                    launch {
                        database.withTransaction {
                            transactionHeld.complete(Unit)
                            finishTransaction.await()
                        }
                    }
                transactionHeld.await()
                val request = FeedRequest.Jump(older.localDay)
                val jump = launch(start = CoroutineStart.UNDISPATCHED) { controller.load(request) { null } }
                val reopened =
                    try {
                        assertEquals(request, controller.state.value.pending)
                        controller.picker.value = null
                        launch(start = CoroutineStart.UNDISPATCHED) { controller.openPicker() }
                    } finally {
                        finishTransaction.complete(Unit)
                    }
                transaction.join()
                jump.join()
                reopened.join()

                assertEquals(originalFeed, controller.state.value)
                assertEquals(FeedPicker.Ready(listOf(newest.localDay, older.localDay)), controller.picker.value)
                controller.load(request) { null }
                assertEquals(FeedAnchor(older.feedCursor, 0, atHeader = true), controller.state.value.anchor)
                assertNull(controller.picker.value)
            }
        }

    private suspend fun olderPages(
        feed: FeedRepository,
        first: FeedWindow,
    ): FeedWindow {
        var window = first
        repeat(3) { if (window.hasOlder) window = feed.extend(window, FeedDirection.Older) }
        return window
    }

    private fun entry(
        id: String,
        instant: String,
    ): EntryEntity {
        val saved = Instant.parse(instant).atZone(ZoneId.of("Asia/Kolkata"))
        return EntryEntity(
            id,
            id,
            saved.toInstant().toEpochMilli(),
            saved.zone.id,
            saved.offset.totalSeconds,
            saved.toLocalDate().toString(),
            saved.hour * 60 + saved.minute,
            createdMs = 1,
            updatedMs = 1,
        )
    }

    private suspend fun withDatabase(test: suspend (KladdeDatabase) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        try {
            test(database)
        } finally {
            database.close()
        }
    }
}
