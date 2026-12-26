package com.kladde.app.composer

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class PhotoReorderPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun namedActionsMoveTheCurrentAttachmentsAndDisableBothEdges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        try {
            val entries = EntriesRepository(database)
            val initial = listOf("synthetic-sky", "synthetic-park")
            runBlocking {
                val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(Instant.EPOCH, ZoneOffset.UTC)))
                initial.forEach { id ->
                    database.mediaDao().insert(MediaEntity(id, "image", "image/png", byteCount = 8, createdMs = 1))
                }
                database.draftDao().insertDraftMedia(
                    initial.mapIndexed { index, id ->
                        DraftMediaEntity(draft.stamp.id.value, index, id)
                    },
                )
            }
            val controller = ComposerController(VaultComposerDrafts(entries), scope)
            compose.setContent {
                if (visible.value) {
                    KladdeTheme(reducedMotion = true) {
                        ComposerBar(controller, PortablePreferences(), collapse = false, availableHeight = 400.dp)
                    }
                }
            }
            compose.waitUntil(8_000) { controller.state.value.mediaIds == initial }
            val earlier = context.getString(R.string.composer_move_attachment_earlier)
            val later = context.getString(R.string.composer_move_attachment_later)
            compose
                .onNodeWithContentDescription(context.getString(R.string.composer_attachment_options, 1))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            compose.onNodeWithText(earlier).assertIsNotEnabled()
            compose.onNodeWithText(later).assertIsEnabled().performClick()
            compose.waitUntil(8_000) { controller.state.value.mediaIds == initial.reversed() }
            assertEquals(initial.reversed(), runBlocking { entries.recover(DraftSlot.New)?.stamp?.mediaIds })

            compose
                .onNodeWithContentDescription(context.getString(R.string.composer_attachment_options, 2))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            compose.onNodeWithText(later).assertIsNotEnabled()
            compose.onNodeWithText(earlier).assertIsEnabled().performClick()
            compose.waitUntil(8_000) { controller.state.value.mediaIds == initial }
            assertEquals(initial, runBlocking { entries.recover(DraftSlot.New)?.stamp?.mediaIds })
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            scope.cancel()
            database.close()
        }
    }
}
