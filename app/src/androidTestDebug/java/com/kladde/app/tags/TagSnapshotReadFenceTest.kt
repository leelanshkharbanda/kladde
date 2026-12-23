package com.kladde.app.tags

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.composer.ComposerText
import com.kladde.app.composer.withText
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.TagEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedRepository
import com.kladde.app.media.MediaRepository
import com.kladde.app.tagging.TagOption
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class TagSnapshotReadFenceTest {
    @Test
    fun tagSnapshotDoesNotQueueBehindTheWriteExecutorAndKeepsOneCellPerDay() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val query = Executors.newSingleThreadExecutor()
            val transaction = Executors.newSingleThreadExecutor()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, KladdeDatabase::class.java)
                    .setQueryExecutor(query)
                    .setTransactionExecutor(transaction)
                    .build()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val fixture = VaultSession(generation, key)
            key.fill(0)
            val writerEntered = CountDownLatch(1)
            val releaseWriter = CountDownLatch(1)
            try {
                db.media = MediaRepository.openForSession(context, db, fixture)
                val library = TagsRepository(db)
                val entries = EntriesRepository(db)
                val tea = TagOption(UUID.randomUUID().toString(), "Tea", "tea", "🍵")
                val work = TagOption(UUID.randomUUID().toString(), "Work", "work", null)
                val empty = TagOption(UUID.randomUUID().toString(), "Quiet", "quiet", null)
                listOf(tea, work, empty).forEach { tag ->
                    db.tagDao().insertTag(TagEntity(tag.id, tag.name, tag.nameKey, tag.emoji, 1, 1))
                }
                val first = publish(entries, "2028-02-29T07:30:00Z", "First #tea and #Tea")
                val second = publish(entries, "2028-02-29T15:30:00Z", "Second cup", tea)
                val nextMonth = publish(entries, "2028-03-01T08:00:00Z", "March cup", tea)
                val sentinel = publish(entries, "2028-02-29T17:30:00Z", "Other #work", work)
                val day = LocalDate.of(2028, 2, 29)
                val march = day.plusDays(1)
                val range = TagActivityRange(day.withDayOfMonth(1), march.plusMonths(1))

                transaction.execute {
                    writerEntered.countDown()
                    releaseWriter.await(20, TimeUnit.SECONDS)
                }
                assertTrue("Fixture did not occupy the write executor", writerEntered.await(5, TimeUnit.SECONDS))
                val snapshot =
                    checkNotNull(
                        withTimeout(5_000) {
                            library.observeDetail(tea.id, range, day, limit = 1).first()
                        },
                    )
                assertEquals(tea.id, snapshot.tag.id)
                val directory = withTimeout(5_000) { library.observeDirectory().first() }
                assertEquals(listOf("Quiet" to 0, "Tea" to 3, "Work" to 1), directory.map { it.tag.name to it.postCount })
                assertEquals(listOf(tea.id), directory.filter { it.matches("＃ＴＥ") }.map { it.tag.id })
                assertEquals(emptyList<TagDirectoryItem>(), directory.filter { it.matches("##tea") })
                val unused = checkNotNull(withTimeout(5_000) { library.observeDetail(empty.id, range).first() })
                assertEquals(empty.id, unused.tag.id)
                assertEquals(emptyList<String>(), unused.entries.map { it.id })
                assertEquals(null, withTimeout(5_000) { library.observeDetail("missing-tag", range).first() })
                assertEquals(listOf(day to 2, march to 1), snapshot.days.map { it.date to it.postCount })
                assertEquals(listOf(second), snapshot.entries.map { it.id })
                val nextPage =
                    checkNotNull(
                        withTimeout(5_000) {
                            library.observeDetail(tea.id, range, day, before = checkNotNull(snapshot.nextPage), limit = 1).first()
                        },
                    )
                assertEquals(listOf(first), nextPage.entries.map { it.id })
                releaseWriter.countDown()

                val live = Channel<TagDetail?>(Channel.BUFFERED)
                val subscription =
                    launch {
                        library.observeDetail(tea.id, range).collect { live.send(it) }
                    }
                try {
                    val initial = checkNotNull(withTimeout(5_000) { live.receive() })
                    assertEquals(listOf(nextMonth, second, first), initial.entries.map { it.id })
                    val stored = checkNotNull(db.tagDao().getTagById(tea.id))
                    db.tagDao().updateTag(stored.copy(name = "Chai", nameKey = "chai", emoji = "🫖"))
                    val refresh = checkNotNull(withTimeout(5_000) { live.receive() })
                    assertEquals(tea.copy(name = "Chai", nameKey = "chai", emoji = "🫖"), refresh.tag)
                    assertEquals(initial.days, refresh.days)
                    assertEquals(initial.entries.map { it.id }, refresh.entries.map { it.id })
                    assertEquals("First #tea and #Tea", entries.getEntry(first)?.body)
                    assertEquals("Other #work", entries.getEntry(sentinel)?.body)
                    assertEquals(listOf(work.id), db.tagDao().getEntryTags(sentinel).map { it.tagId })
                    val feed = FeedRepository(db).read(null).window.tags
                    assertEquals(listOf(tea.id to "Chai"), feed.getValue(first).map { it.tagId to it.name })
                    assertEquals(listOf(work.id to "Work"), feed.getValue(sentinel).map { it.tagId to it.name })
                } finally {
                    subscription.cancelAndJoin()
                    live.close()
                }
            } finally {
                releaseWriter.countDown()
                fixture.close()
                db.close()
                query.shutdownNow()
                transaction.shutdownNow()
                context.noBackupFilesDir
                    .resolve("media")
                    .resolve(generation)
                    .deleteRecursively()
            }
        }

    private suspend fun publish(
        entries: EntriesRepository,
        at: String,
        body: String,
        picked: TagOption? = null,
    ): String {
        val moment = EntryMoment.fromInstant(Instant.parse(at), ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val payload = draft.payload.withText(ComposerText.at(body, body.length, body.length))
        val tags = payload.tags + listOfNotNull(picked?.let { DraftTag(DraftIdentity.Existing(it.id), true) })
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, payload.copy(tags = tags)))
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }
}
