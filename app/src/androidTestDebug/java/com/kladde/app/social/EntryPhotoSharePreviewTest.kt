package com.kladde.app.social

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class EntryPhotoSharePreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun photoSlotOpensSanitizedPreviewCancelsAndConfirmsOnce() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val bytes = syntheticPng()
            val entry =
                EntryEntity(
                    id = "e1111111-1111-1111-1111-111111111111",
                    body = "Synthetic photo note",
                    occurredMs = 1_796_922_600_000L,
                    zoneId = "UTC",
                    offsetSec = 0,
                    localDay = "2026-12-10",
                    minute = 600,
                    createdMs = 1_796_922_600_000L,
                    updatedMs = 1_796_922_600_000L,
                )
            runBlocking {
                database.entryDao().insert(entry)
                database.mediaDao().insert(MediaEntity("m1", "image", "image/png", bytes.size.toLong(), 2, 1, createdMs = 0))
                database.mediaDao().insertEntryMedia(listOf(EntryMediaEntity(entry.id, 0, "m1")))
            }
            var available = true
            val confirmed = mutableListOf<String>()
            val confirmation = PhotoShareConfirmation(database.mediaDao()) { visible.value && it.entryId == entry.id }
            val host =
                EntryPhotoShareHost(
                    isCurrent = { visible.value },
                    prepare = { entryId, mediaId ->
                        if (!available) return@EntryPhotoShareHost null
                        val request = confirmation.begin(entryId, mediaId) ?: return@EntryPhotoShareHost null
                        val selected = confirmation.resolve(request) ?: return@EntryPhotoShareHost null
                        confirmation.present(request, PreparedSharePhoto.fromSelectedBytes(request, selected, bytes))
                    },
                    cancel = { preview -> if (preview != null) confirmation.cancel(preview.request) },
                    onConfirmed = { preview ->
                        val taken = confirmation.confirm(preview) ?: return@EntryPhotoShareHost false
                        confirmed += "${taken.entryId}:${taken.mediaId}:${taken.mime}"
                        taken.clear()
                        true
                    },
                    close = confirmation::close,
                )
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryDetailScreen(
                            entry.id,
                            DetailRepository(database),
                            EntriesRepository(database),
                            onClose = {},
                            onEdit = {},
                            photoShare = host,
                        )
                    }
                }
            }
            val slot = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.social_preview_photo_slot, 1)
            val share = label(R.string.social_android_share_sheet)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(entry.body).fetchSemanticsNodes().size == 1 }

            compose.onNodeWithContentDescription(slot).performClick()
            waitForText(share)
            compose.onNodeWithText(label(R.string.social_photo_share_disclosure)).assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.action_cancel)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertTrue(confirmed.isEmpty()) }

            available = false
            compose.onNodeWithContentDescription(slot).performClick()
            waitForText(label(R.string.social_photo_share_unavailable))
            compose.onNodeWithText(share).assertDoesNotExist()
            compose.onNodeWithContentDescription(label(R.string.action_cancel)).performClick()

            available = true
            compose.onNodeWithContentDescription(slot).performClick()
            waitForText(share)
            compose.onNodeWithText(share).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { assertEquals(listOf("${entry.id}:m1:image/jpeg"), confirmed) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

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
