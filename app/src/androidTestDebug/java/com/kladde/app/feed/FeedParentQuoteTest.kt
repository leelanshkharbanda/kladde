package com.kladde.app.feed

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedParentQuoteTest {
    @Test
    fun aPagedReplyQuotesItsCurrentSavedRootAndDoesNotKeepADeletedQuote() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val prefix = "🙂".repeat(160)
                val root = row("root", 100, prefix + " outside the preview")
                val unrelated = row("unrelated", 50, root.body)
                val older = row("older", 200, "Earlier reply", root.id)
                val newer = row("newer", 300, "Latest reply", root.id)
                for (entry in listOf(root, unrelated, older, newer)) db.entryDao().insert(entry)

                val feed = FeedRepository(db, pageSize = 1)
                val first = feed.read(null).window
                assertEquals(listOf(newer.id), first.rows.map { it.id })
                assertEquals(mapOf(newer.id to FeedParentQuote(newer.id, root.id, prefix)), first.parentQuotes)

                val second = feed.extend(first, FeedDirection.Older)
                assertEquals(listOf(newer.id, older.id), second.rows.map { it.id })
                assertEquals(
                    mapOf(newer.id to FeedParentQuote(newer.id, root.id, prefix), older.id to FeedParentQuote(older.id, root.id, prefix)),
                    second.parentQuotes,
                )

                val anchor = FeedAnchor(newer.feedCursor, 17)
                val refreshes = Channel<FeedLoad>(Channel.UNLIMITED)
                val observing = launch { feed.changes.collect { refreshes.send(feed.read(anchor)) } }
                try {
                    val original = withTimeout(5_000) { refreshes.receive() }
                    assertEquals(anchor, original.anchor)
                    assertEquals(prefix, original.window.parentQuotes[newer.id]?.body)
                    val originalCount = db.entryDao().countAll()

                    db.entryDao().update(root.copy(body = "Updated saved parent", revision = 2))
                    val edited = withTimeout(5_000) { refreshes.receive() }
                    assertEquals(anchor, edited.anchor)
                    assertEquals(originalCount, db.entryDao().countAll())
                    assertEquals("Updated saved parent", edited.window.parentQuotes[newer.id]?.body)

                    val refreshed = feed.extend(second, FeedDirection.Older)
                    assertEquals(listOf(newer.id, older.id, root.id), refreshed.rows.map { it.id })
                    assertEquals(
                        mapOf(
                            newer.id to FeedParentQuote(newer.id, root.id, "Updated saved parent"),
                            older.id to FeedParentQuote(older.id, root.id, "Updated saved parent"),
                        ),
                        refreshed.parentQuotes,
                    )
                    assertNull(refreshed.parentQuotes[root.id])

                    val entries = EntriesRepository(db)
                    val deletion = requireNotNull(entries.deletionImpact(root.id))
                    assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(deletion))
                    val current = withTimeout(5_000) { refreshes.receive() }
                    assertEquals(anchor, current.anchor)
                    assertNull(
                        current.window.rows
                            .first { it.id == newer.id }
                            .parentId,
                    )
                    assertTrue(current.window.parentQuotes.isEmpty())
                    assertTrue(feed.extend(refreshed, FeedDirection.Older).parentQuotes.isEmpty())
                    assertEquals(unrelated, entries.getEntry(unrelated.id))
                } finally {
                    observing.cancelAndJoin()
                }
            } finally {
                db.close()
            }
        }

    private fun row(
        id: String,
        ms: Long,
        body: String,
        parentId: String? = null,
    ) = EntryEntity(id, body, ms, "UTC", 0, "1970-01-01", 0, parentId = parentId, createdMs = 1, updatedMs = 1)
}
