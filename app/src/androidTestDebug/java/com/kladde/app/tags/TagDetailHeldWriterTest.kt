package com.kladde.app.tags

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.tagging.TagOption
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class TagDetailHeldWriterTest {
    @Test fun committedTagDetailReturnsBeforeAnIndependentWriterReleasesAndRefreshesAfterCommit() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            assumeTrue(InstrumentationRegistry.getArguments().getString("audit60TagDetail") == "disposable")
            assertEquals("com.kladde.app.debug", instrumentation.targetContext.packageName)
            assertEquals(37, Build.VERSION.SDK_INT)
            assertEquals("ranchu", Build.HARDWARE)
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = withTimeout(LIMIT_MS) { fixture.open(VaultOpenMode.CREATE) }
                val library = TagsRepository(db)
                val entries = EntriesRepository(db)
                val tea = (library.add("Tea") as TagWriteResult.Saved).tag
                val quiet = (library.add("Quiet") as TagWriteResult.Saved).tag
                val day = LocalDate.of(2028, 2, 29)
                val range = TagActivityRange.month(YearMonth.from(day))
                val first = publish(entries, day, 8, "First synthetic tea entry", tea)
                val second = publish(entries, day, 11, "Second synthetic tea entry", tea)
                val unrelated = publish(entries, day, 16, "Unrelated before commit", null)
                val firstRow = checkNotNull(entries.getEntry(first))
                val secondRow = checkNotNull(entries.getEntry(second))
                val cursor = TagHistoryCursor(secondRow.localDay, secondRow.occurredMs, second)
                val before = TagDetail(tea, listOf(TagActivityDay(day, 2)), listOf(secondRow), cursor)
                val renamed = tea.copy(name = "Chai", nameKey = "chai")
                val after = TagDetail(renamed, listOf(TagActivityDay(day, 1)), listOf(firstRow), null)
                val watch = library.observeDetail(tea.id, range, selectedDay = day, limit = 1)
                val observed = Channel<TagDetail?>(Channel.CONFLATED)
                val collector = launch { watch.collect { observed.send(it) } }
                try {
                    withTimeout(LIMIT_MS) { assertEquals(before, observed.receive()) }
                    val entered = CompletableDeferred<Unit>()
                    val committed = CompletableDeferred<Unit>()
                    val holding = AtomicBoolean(false)
                    val release = CountDownLatch(1)
                    val writer =
                        Thread({
                            try {
                                val sql = db.openHelper.writableDatabase
                                sql.query("PRAGMA journal_mode").use { cursor ->
                                    check(cursor.moveToFirst() && cursor.getString(0).equals("wal", ignoreCase = true))
                                }
                                sql.beginTransactionNonExclusive()
                                try {
                                    sql.execSQL("UPDATE entry SET body=? WHERE id=?", arrayOf("Unrelated after commit", unrelated))
                                    holding.set(true)
                                    entered.complete(Unit)
                                    check(release.await(15, TimeUnit.SECONDS)) { "Tag observer test did not release writer" }
                                    sql.execSQL(
                                        "UPDATE tag SET name=?, name_key=? WHERE id=?",
                                        arrayOf(renamed.name, renamed.nameKey, tea.id),
                                    )
                                    sql.execSQL("DELETE FROM entry_tag WHERE entry_id=? AND tag_id=?", arrayOf(second, tea.id))
                                    sql.setTransactionSuccessful()
                                } finally {
                                    holding.set(false)
                                    sql.endTransaction()
                                }
                                db.invalidationTracker.refreshAsync()
                                committed.complete(Unit)
                            } catch (failure: Throwable) {
                                entered.completeExceptionally(failure)
                                committed.completeExceptionally(failure)
                            }
                        }, "synthetic-tag-detail-writer")
                    writer.start()
                    try {
                        withTimeout(LIMIT_MS) { entered.await() }
                        report("writer-held-wal")
                        val directory = withTimeout(LIMIT_MS) { library.observeDirectory().first() }
                        assertEquals(listOf(quiet.id to 0, tea.id to 2), directory.map { it.tag.id to it.postCount })
                        assertTrue(holding.get())
                        report("directory-returned-before-release")
                        withTimeout(LIMIT_MS) { assertEquals(before, watch.first()) }
                        assertTrue("Tag Detail must finish before the independent writer releases", holding.get())
                        assertFalse(committed.isCompleted)
                        report("detail-returned-before-release")
                    } finally {
                        release.countDown()
                        writer.join(LIMIT_MS)
                        if (writer.isAlive) {
                            writer.interrupt()
                            writer.join(LIMIT_MS)
                        }
                        check(!writer.isAlive) { "Synthetic writer did not stop" }
                    }
                    withTimeout(LIMIT_MS) {
                        committed.await()
                        assertEquals(after, observed.receive())
                        assertEquals("Unrelated after commit", entries.getEntry(unrelated)?.body)
                        assertEquals(TagDetail(quiet, emptyList(), emptyList(), null), library.observeDetail(quiet.id, range).first())
                        assertNull(library.observeDetail("missing-tag", range).first())
                    }
                    report("detail-refreshed-after-commit")
                } finally {
                    collector.cancelAndJoin()
                }
            }
        }

    private suspend fun publish(
        entries: EntriesRepository,
        date: LocalDate,
        hour: Int,
        body: String,
        tag: TagOption?,
    ): String {
        val moment = EntryMoment.fromInstant(date.atTime(hour, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val selected = listOfNotNull(tag?.let { DraftTag(DraftIdentity.Existing(it.id), picked = true) })
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body, tags = selected)))
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }

    private fun report(phase: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "\nAUDIT60_TAG_DETAIL phase=$phase\n")
            },
        )
    }

    private companion object {
        const val LIMIT_MS = 5_000L
    }
}
