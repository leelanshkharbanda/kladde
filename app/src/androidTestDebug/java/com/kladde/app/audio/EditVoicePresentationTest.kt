package com.kladde.app.audio

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.EntryEditScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class EditVoicePresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun recordingInEditDropsUnkeptAudioAndSavesOnlyTheKeptTakeOnTheSameEntry() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val database = runBlocking { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(database)
            val entry =
                runBlocking {
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    val written = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "A walk home.")))
                    (entries.publish(written.stamp) as PublishResult.Published).entryId
                }
            val slot = DraftSlot.Edit(entry)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val editor = ComposerController(VaultComposerDrafts(entries, slot), scope)
            val notes = VaultVoiceNotes(database.media, fixture.session)
            val durations = ArrayDeque(listOf(320, 760))
            val visible = mutableStateOf(true)
            val saved = AtomicReference<String?>(null)
            VoiceCapture(context, fixture.session, notes) { _, activate ->
                val recording = TestRecording(syntheticVoiceTone(durations.removeFirst(), 440.0))
                if (activate(recording) {}) recording else error("Synthetic voice recording did not start")
            }.use { capture ->
                try {
                    compose.setContent {
                        KladdeTheme(reducedMotion = true) {
                            if (visible.value) {
                                EntryEditScreen(
                                    entry,
                                    editor,
                                    entries,
                                    PortablePreferences(),
                                    onClose = {},
                                    onSaved = { saved.set(it) },
                                    media = database.media,
                                    voiceNotes = notes,
                                    voice =
                                        VoiceComposerControls(
                                            capture,
                                            start = { editor.prepareVoice(capture::start) },
                                            notice = null,
                                            discardOnExit = true,
                                        ),
                                )
                            }
                        }
                    }
                    compose.waitUntil(8_000) { editor.state.value.editable }
                    val draftId = checkNotNull(editor.state.value.draftId)

                    fun record() {
                        compose
                            .onNodeWithContentDescription(context.getString(R.string.composer_voice))
                            .performScrollTo()
                            .performClick()
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(context.getString(R.string.voice_stop)).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithText(context.getString(R.string.voice_stop)).performScrollTo().performClick()
                    }

                    record()
                    compose.onNodeWithText(context.getString(R.string.voice_keep)).assertExists()
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                    assertEquals(VoiceCaptureState.Idle, capture.state.value.forDraft(draftId))
                    assertEquals(emptyList<String>(), runBlocking { entries.recover(slot)?.stamp?.mediaIds })

                    compose.runOnIdle { visible.value = true }
                    record()
                    compose.onNodeWithText(context.getString(R.string.voice_keep)).performScrollTo().performClick()
                    compose.waitUntil(8_000) { editor.state.value.mediaIds.size == 1 }
                    val keptId =
                        editor.state.value.mediaIds
                            .single()
                    assertEquals(emptyList<String>(), runBlocking { database.mediaDao().getEntryMedia(entry).map { it.mediaId } })

                    compose.onNodeWithText(context.getString(R.string.detail_save_changes)).performScrollTo().performClick()
                    compose.waitUntil(8_000) { saved.get() == entry }
                    runBlocking {
                        assertEquals("A walk home.", entries.getEntry(entry)?.body)
                        assertEquals(listOf(entry), entries.readPage(2).map { it.id })
                        assertEquals(listOf(keptId), database.mediaDao().getEntryMedia(entry).map { it.mediaId })
                        assertEquals(mapOf(keptId to 760L), database.media.voiceDurations(listOf(keptId)))
                        assertNull(entries.recover(slot))
                    }
                } finally {
                    scope.cancel()
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                }
            }
        }
    }

    private class TestRecording(
        private var take: VoiceTake?,
    ) : VoiceRecording {
        @Synchronized override fun read() = if (take != null) VoiceRecording.Read.IDLE else VoiceRecording.Read.ENDED

        @Synchronized override fun durationMs() = take?.durationMs ?: 0

        @Synchronized override fun finish(keep: Boolean): VoiceTake? {
            val result = take.also { take = null }
            if (keep) return result
            result?.close()
            return null
        }
    }
}
