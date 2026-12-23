package com.kladde.app.entries

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DraftAttachmentOwnershipTest {
    @Test
    fun savingTheSameDraftThroughUpsertRetainsItsAttachment() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val drafts = db.draftDao()
                val original = DraftEntity("draft", "new", payloadVersion = 1, payload = "{}", revision = 1, updatedMs = 1)
                val attachment = DraftMediaEntity("draft", 0, "photo")
                db.mediaDao().insert(MediaEntity("photo", "image", "image/png", byteCount = 8, createdMs = 1))
                drafts.upsert(original)
                drafts.insertDraftMedia(listOf(attachment))

                val updated = original.copy(revision = 2, updatedMs = 2)
                drafts.upsert(updated)

                assertEquals(updated, drafts.getBySlot("new"))
                assertEquals(listOf(attachment), drafts.getDraftMedia("draft"))
            } finally {
                db.close()
            }
        }
}
