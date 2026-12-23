package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class NewDraftRepositoryTest {
    @Test
    fun discardingNewDraftRejectsOutOfOrderAndPostDiscardAutosaves() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:29:00Z"), ZoneId.of("Asia/Kolkata"))
                val repo = EntriesRepository(db)
                val draft = checkNotNull(repo.begin(DraftSlot.New, moment))
                val payload = draft.payload.copy(body = "Revised draft", selection = TextSelection(13, 7))
                val saved = JournalDraft(draft.stamp.copy(revision = 2), payload)
                assertEquals(saved, repo.autosave(draft.stamp.id, 2, payload))
                assertNull(repo.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Older draft")))

                val reopened = EntriesRepository(db)
                assertEquals(saved, reopened.recover(DraftSlot.New))
                assertTrue(reopened.discard(draft.stamp.id))
                assertNull(reopened.recover(DraftSlot.New))

                val next = checkNotNull(reopened.begin(DraftSlot.New, moment))
                assertNotEquals(draft.stamp.id, next.stamp.id)
                assertNull(repo.autosave(draft.stamp.id, 3, payload))
                assertEquals(next, reopened.recover(DraftSlot.New))
                assertTrue(reopened.readPage(1).isEmpty())
            } finally {
                db.close()
            }
        }
}
