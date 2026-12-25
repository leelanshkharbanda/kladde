package com.kladde.app.social

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SocialRepositoryTest {
    @Test
    fun repeatingExplicitBookmarkDoesNotRetimestampItAndNextChoiceClearsIt() =
        runBlocking {
            withDatabase { database ->
                database.entryDao().insert(entry("post", 100))
                var now = 200L
                val social = SocialRepository(database) { now }
                assertTrue(social.setBookmark("post", true))
                now = 300L
                assertTrue(social.setBookmark("post", true))
                assertEquals(listOf("post" to 200L), social.observeBookmarks().first().map { it.id to it.bookmarkedMs })

                assertTrue(social.setBookmark("post", false))
                assertTrue(social.setBookmark("post", false))
                assertTrue(social.observeBookmarks().first().isEmpty())
                assertFalse(social.setBookmark("missing", true))
            }
        }

    @Test
    fun equalTimeRepliesSortByIdAndParentDeletionClearsQuoteWithoutRemovingBookmark() =
        runBlocking {
            withDatabase { database ->
                val dao = database.entryDao()
                dao.insert(entry("root", 300))
                dao.insert(entry("reply-b", 100, "root"))
                dao.insert(entry("reply-a", 100, "root"))
                dao.insert(entry("unrelated", 200))
                val social = SocialRepository(database) { 400 }

                val thread = checkNotNull(social.observeThread("reply-b").first())
                assertEquals("reply-b", thread.selected.id)
                assertEquals("root", thread.quote?.id)
                assertEquals(listOf("reply-a", "reply-b"), thread.replies.map { it.id })
                assertEquals(thread.replies, social.observeThread("root").first()?.replies)
                assertNull(social.observeThread("missing").first())
                assertTrue(social.setBookmark("reply-b", true))

                dao.deleteById("root")
                val promoted = checkNotNull(SocialRepository(database).observeThread("reply-b").first())
                assertEquals("reply-b", promoted.root.id)
                assertEquals("reply-b", promoted.selected.body)
                assertNull(promoted.quote)
                assertTrue(promoted.replies.isEmpty())
                assertEquals(listOf("reply-b" to 400L), social.observeBookmarks().first().map { it.id to it.bookmarkedMs })
            }
        }

    private fun entry(
        id: String,
        occurredMs: Long,
        parentId: String? = null,
    ) = EntryEntity(id, id, occurredMs, "UTC", 0, "1970-01-01", 0, parentId = parentId, createdMs = 1, updatedMs = 1)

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
