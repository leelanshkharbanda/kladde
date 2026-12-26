package com.kladde.app.social

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.UUID

class PhotoShareLabelEvidenceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val evidence get() = args.getString("kladdePhotoShareEvidence") == "true"
    private val dark get() = args.getString("kladdePhotoShareTheme") == "dark"
    private val theme get() = if (dark) "dark" else "light"

    @Test
    fun visibleSlotsOpenExactSanitizedPreviewWithoutSending() {
        Fixture(context).use { fixture ->
            val db = fixture.db
            val visible = mutableStateOf(true)
            val entry =
                EntryEntity(
                    id = "ab111111-1111-4111-8111-111111111111",
                    body = "Two synthetic pocket photographs.",
                    occurredMs = 1_796_922_600_000L,
                    zoneId = "UTC",
                    offsetSec = 0,
                    localDay = "2026-12-10",
                    minute = 600,
                    createdMs = 1_796_922_600_000L,
                    updatedMs = 1_796_922_600_000L,
                )
            val colors = listOf(Color.rgb(31, 91, 171), Color.rgb(176, 78, 54))
            val originals = colors.map(::syntheticPng)
            val ids =
                runBlocking {
                    db.entryDao().insert(entry)
                    originals
                        .map { bytes ->
                            db.media.importImage(MediaOwner.Entry(entry.id), bytes.inputStream(), 96, 96, "image/png").id
                        }.also { assertEquals(it, db.mediaDao().getEntryMedia(entry.id).map { link -> link.mediaId }) }
                }
            val prepared = mutableListOf<String>()
            val cancelled = mutableListOf<String>()
            var confirmed = 0
            val confirmation = PhotoShareConfirmation(db.mediaDao()) { visible.value && it.entryId == entry.id }
            val host =
                EntryPhotoShareHost(
                    isCurrent = { visible.value },
                    prepare = { entryId, mediaId ->
                        val request = confirmation.begin(entryId, mediaId) ?: return@EntryPhotoShareHost null
                        val selected = confirmation.resolve(request) ?: return@EntryPhotoShareHost null
                        val bytes = db.media.readSelectedPublishedPhoto(selected) ?: return@EntryPhotoShareHost null
                        val preview =
                            try {
                                withContext(Dispatchers.Default) { PreparedSharePhoto.fromSelectedBytes(request, selected, bytes) }
                            } finally {
                                bytes.fill(0)
                            }
                        confirmation.present(request, preview)?.also { prepared += it.request.mediaId }
                    },
                    cancel = { preview ->
                        if (preview != null) {
                            cancelled += preview.request.mediaId
                            confirmation.cancel(preview.request)
                        }
                    },
                    onConfirmed = {
                        confirmed++
                        false // No Android share sheet or outside file/provider in this fixture.
                    },
                    close = confirmation::close,
                )
            try {
                compose.setContent {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        if (visible.value) {
                            EntryDetailScreen(
                                entry.id,
                                DetailRepository(db),
                                EntriesRepository(db),
                                onClose = {},
                                onEdit = {},
                                media = db.media,
                                photoShare = host,
                            )
                        }
                    }
                }
                waitForText(entry.body)
                for (index in 1..2) {
                    val inspected = compose.onNodeWithContentDescription(context.getString(R.string.photo_open_preview, index))
                    awaitColor(inspected, colors[index - 1])
                    compose
                        .onNodeWithContentDescription(context.getString(R.string.social_preview_photo_slot, index))
                        .assertIsDisplayed()
                        .assertIsEnabled()
                        .assertHeightIsAtLeast(48.dp)
                        .assertWidthIsAtLeast(48.dp)
                    compose.onNodeWithText(visibleLabel(index)).assertIsDisplayed()
                }
                if (evidence) save(compose.onRoot(), "photo-share-$theme-detail.png")

                // Inspect is still the separate original viewer, with its own index and no sharing.
                compose
                    .onNodeWithContentDescription(context.getString(R.string.photo_open_preview, 2))
                    .performTouchInput { click() }
                waitForText(context.getString(R.string.photo_viewer_position, 2, 2))
                awaitColor(compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_item_label, 2, 2)), colors[1])
                pressBack()
                waitForText(visibleLabel(2))
                compose.runOnIdle {
                    assertTrue(prepared.isEmpty())
                    assertEquals(0, confirmed)
                }

                val sheetTitle = context.getString(R.string.social_preview_photo_share)
                val continueLabel = context.getString(R.string.social_android_share_sheet)
                val previewDescription = context.getString(R.string.social_photo_share_preview_description)
                for (index in listOf(2, 1)) {
                    // The actual visible wording is the touch target, not a hidden accessibility-only path.
                    compose.onNodeWithText(visibleLabel(index)).assertIsDisplayed().performTouchInput { click() }
                    waitForText(continueLabel)
                    compose.onNodeWithText(context.getString(R.string.social_photo_share_disclosure)).assertIsDisplayed()
                    awaitColor(compose.onNodeWithContentDescription(previewDescription), colors[index - 1])
                    compose.runOnIdle {
                        assertEquals(ids[index - 1], prepared.last())
                        assertEquals(0, confirmed)
                    }
                    if (evidence && index == 2) {
                        save(
                            compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, sheetTitle)),
                            "photo-share-$theme-preview2.png",
                        )
                    }
                    if (index == 2) {
                        pressBack()
                    } else {
                        compose
                            .onNodeWithContentDescription(context.getString(R.string.action_cancel))
                            .performTouchInput { click() }
                    }
                    compose.waitUntil(8_000) { compose.onAllNodesWithText(continueLabel).fetchSemanticsNodes().isEmpty() }
                    compose.onNodeWithText(entry.body).assertIsDisplayed()
                    compose.onNodeWithText(visibleLabel(index)).assertIsDisplayed()
                }
                compose.runOnIdle {
                    assertEquals(listOf(ids[1], ids[0]), prepared)
                    assertEquals(listOf(ids[1], ids[0]), cancelled)
                    assertEquals(0, confirmed)
                }
                assertEquals(ids, runBlocking { db.mediaDao().getEntryMedia(entry.id).map { it.mediaId } })
                assertEquals(entry, runBlocking { db.entryDao().getById(entry.id) })
                if (evidence) save(compose.onRoot(), "photo-share-$theme-return.png")
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    private fun visibleLabel(index: Int) = context.getString(R.string.social_share_photo_slot, index)

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    private fun awaitColor(
        node: SemanticsNodeInteraction,
        expected: Int,
    ) {
        compose.waitUntil(8_000) {
            runCatching {
                val bitmap = node.captureToImage().asAndroidBitmap()
                val found = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                kotlin.math.abs(Color.red(found) - Color.red(expected)) < 26 &&
                    kotlin.math.abs(Color.green(found) - Color.green(expected)) < 26 &&
                    kotlin.math.abs(Color.blue(found) - Color.blue(expected)) < 26
            }.getOrDefault(false)
        }
    }

    private fun save(
        node: SemanticsNodeInteraction,
        filename: String,
    ) {
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun syntheticPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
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
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }
}
