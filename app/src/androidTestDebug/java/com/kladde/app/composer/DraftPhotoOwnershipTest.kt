package com.kladde.app.composer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaPurpose
import com.kladde.app.photos.LoadedPhoto
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoSource
import com.kladde.app.photos.loadDraftSessionPhoto
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class DraftPhotoOwnershipTest {
    @Test
    fun onlyCurrentOwnedDraftCanReadDerivedOrLegacyPhotoEvenWithWarmCache() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            Fixture(context).use { fixture ->
                val db = fixture.db
                val entries = EntriesRepository(db)
                val original = png()
                db.entryDao().insert(
                    EntryEntity(
                        id = "draft-photo-root",
                        body = "Synthetic reply root.",
                        localDay = "2026-10-01",
                        minute = 60,
                        occurredMs = 1790816400000L,
                        zoneId = "UTC",
                        offsetSec = 0,
                        createdMs = 1,
                        updatedMs = 1,
                    ),
                )
                val draft = checkNotNull(entries.begin(DraftSlot.New))
                val other = checkNotNull(entries.begin(DraftSlot.Reply("draft-photo-root")))
                val source = PhotoIntake(db, fixture.session)
                val photo =
                    source
                        .attachSelected(
                            checkNotNull(source.begin(draft.stamp.id, PhotoSource.PICKER)),
                            listOf(Uri.parse("content://synthetic/draft-owned")),
                        ) { original.inputStream() }
                        .single() as PhotoItem.Attached
                val mediaId = photo.mediaId
                val draftId = draft.stamp.id.value
                val wrong = other.stamp.id.value
                val reads = CopyOnWriteArrayList<MediaPurpose>()
                db.media.onReadObject = { purpose, _ -> reads.add(purpose) }
                assertTrue(loadDraftSessionPhoto(db.media, draftId, mediaId) is LoadedPhoto.Ready)
                assertEquals(listOf(MediaPurpose.THUMBNAIL), reads.toList())
                assertTrue(loadDraftSessionPhoto(db.media, draftId, mediaId) is LoadedPhoto.Ready)
                assertEquals(1, reads.size)
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, wrong, mediaId))
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, draftId, "not-owned"))
                assertEquals(1, reads.size)

                val legacy = db.media.importImage(MediaOwner.Draft(draftId), original.inputStream(), 8, 8, "image/png")
                reads.clear()
                assertTrue(loadDraftSessionPhoto(db.media, draftId, legacy.id) is LoadedPhoto.Ready)
                assertEquals(listOf(MediaPurpose.ATTACHMENT), reads.toList())
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, wrong, legacy.id))
                val audio =
                    db.media.importAudio(
                        MediaOwner.Draft(draftId),
                        java.util.HexFormat
                            .of()
                            .parseHex(
                                "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000",
                            ).inputStream(),
                        durationMs = 1,
                        declaredMime = "audio/wav",
                    )
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, draftId, audio.id))
                assertEquals(1, reads.size)

                // Authenticated but invalid image derivative; a deliberately open, still-owned draft can recover via original.
                db.media.bitmaps.clear()
                db.media.writeThumbnail(mediaId, original.copyOf(12).inputStream(), "image/png")
                reads.clear()
                assertTrue(loadDraftSessionPhoto(db.media, draftId, mediaId) is LoadedPhoto.Ready)
                assertEquals(listOf(MediaPurpose.THUMBNAIL, MediaPurpose.ATTACHMENT), reads.toList())
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, wrong, mediaId))
                db.media.unlink(MediaOwner.Draft(draftId), mediaId)
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, draftId, mediaId))
                assertEquals(2, reads.size)

                fixture.session.close()
                assertEquals(0, db.media.bitmaps.count())
                assertEquals(LoadedPhoto.Unavailable, loadDraftSessionPhoto(db.media, draftId, legacy.id))
                assertEquals(2, reads.size)
            }
        }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.BLUE)
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private class Fixture(
        val context: Context,
    ) : Closeable {
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val db = runBlocking { KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE) }

        override fun close() {
            session.close()
            context.deleteDatabase(
                com.kladde.app.database.KladdeDatabase
                    .fileNameForGeneration(generation),
            )
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }
}
