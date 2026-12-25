package com.kladde.app.social

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class PhotoShareConfirmationAndroidTest {
    @Test
    fun onlyTheStillLinkedDisplayedImageCanBeConfirmedOnce() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val media = database.mediaDao()
                val bytes = syntheticPng()
                val entry = EntryEntity("entry", "Synthetic", 0, "UTC", 0, "1970-01-01", 0, createdMs = 0, updatedMs = 0)
                database.entryDao().insert(entry)
                database.entryDao().insert(entry.copy(id = "other-entry"))
                media.insert(MediaEntity("chosen", "image", "image/png", bytes.size.toLong(), 2, 1, createdMs = 0))
                media.insert(MediaEntity("other", "image", "image/png", bytes.size.toLong(), 2, 1, createdMs = 0))
                val selectedLink = EntryMediaEntity("entry", 0, "chosen")
                media.insertEntryMedia(listOf(selectedLink, EntryMediaEntity("other-entry", 0, "other")))
                var foreground = true
                PhotoShareConfirmation(media) { foreground && it.entryId == "entry" }.use { owner ->
                    val rejected = checkNotNull(owner.begin("entry", "other"))
                    assertNull(owner.resolve(rejected))

                    suspend fun prepare(request: PhotoShareConfirmation.Request): PreparedSharePhoto {
                        val row = checkNotNull(owner.resolve(request))
                        return checkNotNull(PreparedSharePhoto.fromSelectedBytes(request, row, bytes))
                    }

                    val first = checkNotNull(owner.begin("entry", "chosen"))
                    val photo = prepare(first)
                    val displayed = checkNotNull(owner.present(first, photo))
                    val expected = checkNotNull(displayed.copyBytes())
                    checkNotNull(displayed.copyBytes()).fill(0)

                    val replacement = checkNotNull(owner.begin("entry", "chosen"))
                    assertNull(displayed.copyBytes())
                    assertNull(owner.confirm(displayed))
                    owner.cancel(first)
                    assertNull(owner.present(replacement, photo))
                    val newPreview = checkNotNull(owner.present(replacement, prepare(replacement)))
                    val confirmed = checkNotNull(owner.confirm(newPreview))
                    assertEquals("entry", confirmed.entryId)
                    assertEquals("chosen", confirmed.mediaId)
                    assertEquals("image/jpeg", confirmed.mime)
                    assertArrayEquals(expected, confirmed.copyBytes())
                    assertNull(owner.confirm(newPreview))
                    assertNull(newPreview.copyBytes())
                    confirmed.clear()
                    assertNull(confirmed.copyBytes())

                    val retired = checkNotNull(owner.begin("entry", "chosen"))
                    val unlinked = checkNotNull(owner.present(retired, prepare(retired)))
                    media.clearEntryMedia("entry")
                    assertNull(owner.confirm(unlinked))
                    assertNull(unlinked.copyBytes())

                    media.insertEntryMedia(listOf(selectedLink))
                    val whileOpen = checkNotNull(owner.begin("entry", "chosen"))
                    val afterLock = checkNotNull(owner.present(whileOpen, prepare(whileOpen)))
                    foreground = false
                    assertNull(owner.confirm(afterLock))
                    assertNull(afterLock.copyBytes())
                }
            } finally {
                database.close()
            }
        }

    private fun syntheticPng(): ByteArray =
        ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(intArrayOf(Color.RED, Color.BLUE), 2, 1, Bitmap.Config.ARGB_8888)
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
}
