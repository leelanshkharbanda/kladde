package com.kladde.app.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplyVoiceOwnershipTest {
    @Test fun switchingDraftsNeverTransfersAnUnkeptTakeAndOnlyTheChosenReplyPublishesVoice() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)

                suspend fun saveRoot(body: String): String {
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    val edited = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    return (entries.publish(edited.stamp) as PublishResult.Published).entryId
                }
                val first = DraftSlot.Reply(saveRoot("First fictional thread"))
                val second = DraftSlot.Reply(saveRoot("Second fictional thread"))
                val firstDraft = checkNotNull(entries.begin(first)).stamp.id
                val secondDraft = checkNotNull(entries.begin(second)).stamp.id
                val takes = ArrayDeque(listOf(320, 450, 760))
                val notes = VaultVoiceNotes(db.media, fixture.session)
                VoiceCapture(ApplicationProvider.getApplicationContext<Context>(), fixture.session, notes) { _, activate ->
                    val recording = SyntheticRecording(syntheticVoiceTone(takes.removeFirst(), 440.0))
                    check(activate(recording) {})
                    recording
                }.use { capture ->
                    suspend fun record(draft: DraftId) {
                        capture.start(draft)
                        withTimeout(5_000) { capture.state.first { it.forDraft(draft) is VoiceCaptureState.Recording } }
                    }

                    record(firstDraft)
                    capture.stop(secondDraft)
                    assertTrue(capture.state.value.forDraft(firstDraft) is VoiceCaptureState.Recording)
                    capture.stop(firstDraft)
                    assertEquals(VoiceCaptureState.Review(320, interrupted = false), capture.state.value.forDraft(firstDraft))
                    assertEquals(VoiceCaptureState.Idle, capture.state.value.forDraft(secondDraft))
                    assertFalse(capture.attach(secondDraft))
                    assertTrue(runCatching { capture.preview(secondDraft) }.exceptionOrNull() is IllegalStateException)
                    capture.cancel(secondDraft)
                    assertEquals(VoiceCaptureState.Review(320, interrupted = false), capture.state.value.forDraft(firstDraft))

                    record(secondDraft)
                    assertEquals(VoiceCaptureState.Idle, capture.state.value.forDraft(firstDraft))
                    capture.stop(secondDraft)
                    assertEquals(VoiceCaptureState.Review(450, interrupted = false), capture.state.value.forDraft(secondDraft))
                    capture.cancel(secondDraft)
                    assertFalse(capture.attach(secondDraft))
                    assertTrue(checkNotNull(entries.recover(first)).stamp.mediaIds.isEmpty())
                    assertTrue(checkNotNull(entries.recover(second)).stamp.mediaIds.isEmpty())

                    record(secondDraft)
                    assertTrue(capture.interrupt())
                    assertEquals(VoiceCaptureState.Review(760, interrupted = true), capture.state.value.forDraft(secondDraft))
                    assertTrue(capture.attach(secondDraft))
                    val kept = checkNotNull(entries.recover(second))
                    val mediaId = kept.stamp.mediaIds.single()
                    val posted = entries.publish(kept.stamp) as PublishResult.Published
                    assertEquals(second.rootId, entries.getEntry(posted.entryId)?.parentId)
                    assertEquals(mapOf(mediaId to 760L), db.media.voiceDurations(listOf(mediaId)))
                    assertEquals(listOf(mediaId), db.mediaDao().getEntryMedia(posted.entryId).map { it.mediaId })
                    assertTrue(checkNotNull(entries.recover(first)).stamp.mediaIds.isEmpty())
                    assertEquals(VoiceCaptureView(), capture.state.value)
                }
            }
        }

    private class SyntheticRecording(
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
