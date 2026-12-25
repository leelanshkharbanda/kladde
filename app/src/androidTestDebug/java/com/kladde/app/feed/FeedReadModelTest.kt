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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun attachmentCountsFollowLoadedPagesAndRefreshAfterRemoval() =
        runBlocking {
            withDatabase { database ->
                val feed = FeedRepository(database, pageSize = 2)
                val plain = entry("plain", "2026-12-18T18:26:00Z")
                val mixed = entry("mixed", "2026-12-18T18:27:00Z")
                val mood = entry("mood", "2026-12-18T18:28:00Z").copy(body = "", mood = 4)
                val photo = entry("photo", "2026-12-18T18:29:00Z").copy(body = "", parentId = mixed.id)
                listOf(plain, mixed, mood, photo).forEach { database.entryDao().insert(it) }
                val media = database.mediaDao()
                listOf("p1", "p2", "p3").forEach {
                    media.insert(MediaEntity(it, "image", "image/png", 8, 1, 1, createdMs = 1))
                }
                listOf("v1", "v2").forEach {
                    media.insert(MediaEntity(it, "audio", "audio/wav", 64, durationMs = 500, createdMs = 1))
                }
                media.insert(MediaEntity("unknown", "file", "application/octet-stream", 1, createdMs = 1))
                media.insert(MediaEntity("unlinked", "image", "image/png", 8, 1, 1, createdMs = 1))
                media.insertEntryMedia(
                    listOf(
                        EntryMediaEntity(mixed.id, 0, "p1"),
                        EntryMediaEntity(mixed.id, 1, "p2"),
                        EntryMediaEntity(mixed.id, 2, "v1"),
                        EntryMediaEntity(mood.id, 0, "v2"),
                        EntryMediaEntity(photo.id, 0, "p3"),
                        EntryMediaEntity(mixed.id, 3, "unknown"),
                    ),
                )

                val latest = feed.read(null).window
                assertEquals(setOf(photo.id, mood.id), latest.attachments.keys)
                assertEquals(FeedAttachmentCounts(photo.id, 1, 0, 0), latest.attachments[photo.id])
                assertEquals(FeedAttachmentCounts(mood.id, 0, 1, 0), latest.attachments[mood.id])
                val full = feed.extend(latest, FeedDirection.Older)
                assertEquals(setOf(photo.id, mood.id, mixed.id), full.attachments.keys)
                assertEquals(FeedAttachmentCounts(mixed.id, 2, 1, 1), full.attachments[mixed.id])
                assertFalse(plain.id in full.attachments)
                assertEquals(mixed.id, full.parentQuotes[photo.id]?.rootId)
                val fromOldest = feed.read(FeedAnchor(plain.feedCursor, 0)).window
                assertTrue(fromOldest.hasNewer)
                assertFalse(photo.id in fromOldest.attachments)
                val newer = feed.extend(fromOldest, FeedDirection.Newer)
                assertEquals(FeedAttachmentCounts(photo.id, 1, 0, 0), newer.attachments[photo.id])

                val changed = Channel<Unit>(Channel.CONFLATED)
                val observer = launch { feed.changes.collect { changed.send(Unit) } }
                try {
                    withTimeout(10_000) { changed.receive() }
                    media.clearEntryMedia(mixed.id)
                    withTimeout(10_000) { changed.receive() }
                    val anchor = FeedAnchor(mixed.feedCursor, 16)
                    val refreshed = feed.read(anchor)
                    assertEquals(anchor, refreshed.anchor)
                    assertFalse(mixed.id in refreshed.window.attachments)
                    assertEquals(FeedAttachmentCounts(photo.id, 1, 0, 0), refreshed.window.attachments[photo.id])
                } finally {
                    observer.cancel()
                }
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
