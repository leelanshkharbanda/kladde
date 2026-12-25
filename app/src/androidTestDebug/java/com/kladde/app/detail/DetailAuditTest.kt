package com.kladde.app.detail

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.TransactionTooLargeException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailAuditTest {
    @Test
    fun readWithEmptyAttachmentsAndClosedVaultCancelsCleanly() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            val vault = VaultSession("gen-test", ByteArray(32) { 1 })
            try {
                val entry =
                    EntryEntity(
                        id = "10000000-0000-4000-8000-000000000010",
                        body = "Synthetic journal line",
                        occurredMs = 1_792_598_400_000L,
                        zoneId = "UTC",
                        offsetSec = 0,
                        localDay = "2026-10-21",
                        minute = 480,
                        createdMs = 1_792_598_400_000L,
                        updatedMs = 1_792_598_400_000L,
                    )
                db.entryDao().insert(entry)
                db.searchDao().upsertDocument(entry.id, "Synthetic journal station")
                assertEquals(listOf(entry.id), db.searchDao().matchEntryIds("station"))

                val detail = DetailRepository(db, vault)
                val loaded = checkNotNull(detail.read(entry.id))
                assertEquals(emptyList<DetailAttachment>(), loaded.attachments)
                assertEquals(entry.body, loaded.copyText)

                val entries = EntriesRepository(db)
                val impact = checkNotNull(entries.deletionImpact(entry.id))
                assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(impact))
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("station"))

                vault.close()
                var cancelled = false
                try {
                    detail.read(entry.id)
                } catch (_: CancellationException) {
                    cancelled = true
                }
                assertTrue("Expected CancellationException after vault close", cancelled)
            } finally {
                vault.close()
                db.close()
            }
        }

    @Test
    fun closingVaultCancelsAnIdleDetailObserverWithoutAnotherWrite() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                VaultSession("detail-collector", ByteArray(32)).use { vault ->
                    val entry =
                        EntryEntity(
                            id = "10000000-0000-4000-8000-000000000015",
                            body = "Saved synthetic detail",
                            occurredMs = 0,
                            zoneId = "UTC",
                            offsetSec = 0,
                            localDay = "1970-01-01",
                            minute = 0,
                            createdMs = 0,
                            updatedMs = 0,
                        )
                    db.entryDao().insert(entry)
                    val initial = CompletableDeferred<DetailEntry?>()
                    val repository = DetailRepository(db, vault)
                    val watcher = launch { repository.observe(entry.id).collect { initial.complete(it) } }
                    try {
                        assertEquals(entry.id, withTimeout(5_000) { initial.await() }?.entry?.id)
                        vault.close()
                        withTimeout(5_000) { watcher.join() }
                        assertTrue(watcher.isCancelled)
                    } finally {
                        watcher.cancel()
                    }
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun readKeepsPlaceProvenanceAndAttachmentOrderInTheSameSnapshot() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val id = "10000000-0000-4000-8000-000000000016"
                db.entryDao().insert(
                    EntryEntity(id, "Synthetic place and photos", 0, "UTC", 0, "1970-01-01", 0, createdMs = 0, updatedMs = 0),
                )
                db.entryPlaceDao().upsert(
                    EntryPlaceEntity(id, 285_000_000, 772_000_000, source = PlaceSource.DEVICE.code, accuracyM = 250f),
                )
                val media = db.mediaDao()
                media.insert(MediaEntity("placement-a", "image", "image/png", 8, 1, 1, createdMs = 1))
                media.insert(MediaEntity("placement-b", "image", "image/jpeg", 8, 1, 1, createdMs = 1))
                media.insertEntryMedia(listOf(EntryMediaEntity(id, 1, "placement-a"), EntryMediaEntity(id, 0, "placement-b")))
                val repository = DetailRepository(db)
                val loaded = checkNotNull(repository.read(id))
                assertEquals("28.5000, 77.2000", loaded.placeLabel)
                assertTrue(loaded.placeApproximate)
                assertEquals(
                    listOf(DetailAttachment("placement-b", "image"), DetailAttachment("placement-a", "image")),
                    loaded.attachments,
                )

                db.entryPlaceDao().deleteByEntryId(id)
                val cleared = checkNotNull(repository.read(id))
                assertEquals(null, cleared.placeLabel)
                assertFalse(cleared.placeApproximate)
                assertEquals(loaded.attachments, cleared.attachments)
            } finally {
                db.close()
            }
        }

    @Test
    fun sensitiveClipMarksExtrasAndOversizedWriteDoesNotCrash() {
        assertFalse(tryClipboardWrite { throw TransactionTooLargeException("too large") })
        val context = ApplicationProvider.getApplicationContext<Context>()
        val text = "Met @ana at https://example.org/entry"
        val clip = sensitiveEntryClip("Journal text", text)
        assertEquals(text, clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val oversized = "x".repeat(2 * 1024 * 1024)
        val copied = copyEntryText(context, oversized)
        if (copied) {
            clipboard?.clearPrimaryClip()
        } else {
            assertFalse(copied)
        }
    }
}
