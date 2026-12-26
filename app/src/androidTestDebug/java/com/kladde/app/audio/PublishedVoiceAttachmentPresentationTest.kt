package com.kladde.app.audio

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.cloudspeech.CloudSpeechController
import com.kladde.app.cloudspeech.CloudSpeechTransport
import com.kladde.app.cloudspeech.VaultTranscriptAttemptStore
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.speech.SpeechFailure
import com.kladde.app.speech.VaultSpeech
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PublishedVoiceAttachmentPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun silentPublishedClipPlaysSeeksAndDisclosesExplicitTranscriptOptions(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val voice = VaultVoiceNotes(db.media, fixture.session)
                val draft = checkNotNull(entries.begin(DraftSlot.New))
                checkNotNull(
                    entries.autosave(
                        draft.stamp.id,
                        1,
                        draft.payload.copy(
                            body = "A short voice note from the park.",
                        ),
                    ),
                )
                // Zero Hz generates silent PCM; no microphone, actual recording or external audio.
                val clip = syntheticVoiceTone(12_000, 0.0).use { voice.attach(draft.stamp.id, it) }
                val posted = entries.publish(checkNotNull(entries.recover(DraftSlot.New)).stamp) as PublishResult.Published
                val source = JournalSource.CLOUD_TRANSCRIPTION
                val gate =
                    SourceConsentGate
                        .open(
                            object : SourceConsentStore {
                                override suspend fun enabled() = setOf(source)

                                override suspend fun write(
                                    source: JournalSource,
                                    enabled: Boolean,
                                ) = Unit
                            },
                        ) { SourceAccess.READY }
                        .also { it.setForeground(true) }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val remoteCalls = AtomicInteger()
                val controller =
                    CloudSpeechController(
                        consent = gate,
                        store = VaultTranscriptAttemptStore(db, fixture.session),
                        scope = scope,
                        isVaultOpen = { fixture.session.isOpen },
                        transport =
                            CloudSpeechTransport { _, _ ->
                                remoteCalls.incrementAndGet()
                                error("No provider should be contacted by this test")
                            },
                    )
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val speech = VaultSpeech(context, fixture.session, db)
                val visible = mutableStateOf(true)
                val dark = mutableStateOf(false)
                val detail = DetailRepository(db, fixture.session)

                fun label(id: Int) = context.getString(id)

                fun awaitText(text: String) =
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                    }

                fun awaitIcon(text: String) =
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
                    }

                fun capture(name: String) {
                    if (InstrumentationRegistry.getArguments().getString("kladdeReadingEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }

                fun assertDarkTextPainted(text: String) {
                    val bitmap =
                        compose
                            .onNodeWithText(text)
                            .assertIsDisplayed()
                            .captureToImage()
                            .asAndroidBitmap()
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val bright =
                        pixels.count { pixel ->
                            ((pixel ushr 16) and 0xff) > 100 &&
                                ((pixel ushr 8) and 0xff) > 100 && (pixel and 0xff) > 100
                        }
                    // Semantics alone reported the old dark status, despite its entire rectangle being black.
                    assertTrue("Text must paint visible pixels on the dark canvas: $text", bright > 10)
                }
                try {
                    compose.setContent {
                        KladdeTheme(darkTheme = dark.value, reducedMotion = true) {
                            if (visible.value) {
                                EntryDetailScreen(
                                    posted.entryId,
                                    detail,
                                    entries,
                                    onClose = {},
                                    onEdit = {},
                                    voiceNotes = voice,
                                    cloudSpeech = controller,
                                    speech = speech,
                                    author = "Robin",
                                )
                            }
                        }
                    }
                    val play = label(R.string.voice_play)
                    val pause = label(R.string.voice_pause)
                    val seek = label(R.string.voice_seek)
                    val disclosure = label(R.string.speech_options)
                    val hidden = label(R.string.speech_hide_options)
                    val localAction = label(R.string.speech_generate)
                    val cloudAction = label(R.string.cloudspeech_use_cloud)
                    awaitText(disclosure)
                    awaitIcon(play)
                    compose.onNodeWithContentDescription(seek).assertIsNotEnabled()
                    compose.onNodeWithText(localAction).assertDoesNotExist()
                    compose.onNodeWithText(cloudAction).assertDoesNotExist()
                    assertNull(db.mediaDao().getTranscript(clip.id))
                    capture("reader-voice-compact.png")

                    compose.onNodeWithContentDescription(play).performTouchInput { click(center) }
                    awaitIcon(pause)
                    compose.onNodeWithContentDescription(seek).assertIsEnabled()
                    compose.onNodeWithContentDescription(pause).performTouchInput { click(center) }
                    awaitIcon(play)
                    compose.onNodeWithContentDescription(seek).performTouchInput { click(Offset(width * 0.7f, height * 0.5f)) }
                    compose.waitUntil(5_000) {
                        (7..10).any { second ->
                            val playbackLabel =
                                context.getString(
                                    R.string.voice_playback_time,
                                    String.format(java.util.Locale.ROOT, "0:%02d", second),
                                    "0:12",
                                )
                            compose.onAllNodesWithText(playbackLabel).fetchSemanticsNodes().isNotEmpty()
                        }
                    }
                    capture("reader-voice-seeked.png")
                    compose.onNodeWithText(disclosure).performTouchInput { click(center) }
                    compose.onNodeWithText(localAction).assertIsDisplayed()
                    compose.onNodeWithText(label(R.string.speech_german)).performClick()
                    compose.onNodeWithText(cloudAction).assertIsDisplayed()
                    capture("reader-voice-expanded.png")
                    compose.onNodeWithText(cloudAction).performClick()
                    compose.onNodeWithText(label(R.string.cloudspeech_confirm_title)).assertIsDisplayed()
                    compose.onNodeWithText(label(R.string.cloudspeech_confirm_send)).assertIsNotEnabled()
                    compose.onNodeWithText(label(android.R.string.cancel)).performClick()
                    compose.onNodeWithText(hidden).performClick()
                    compose.onNodeWithText(localAction).assertDoesNotExist()
                    compose.onNodeWithText(cloudAction).assertDoesNotExist()
                    assertNull(db.mediaDao().getTranscript(clip.id))
                    assertEquals(0, remoteCalls.get())

                    // Dark status must be visibly painted, not only present in accessibility semantics.
                    compose.runOnIdle { dark.value = true }
                    compose.onNodeWithText(disclosure).performClick()
                    assertDarkTextPainted(label(R.string.speech_not_started))
                    capture("reader-voice-dark-idle.png")
                    compose.onNodeWithText(hidden).performClick()

                    // A failed attempt is never buried behind the optional disclosure.
                    db.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = clip.id,
                            state = TranscriptState.FAILED.code,
                            locale = "en-US",
                            engine = "fixture",
                            errorCode = SpeechFailure.NoSpeech.code,
                            updatedMs = 1,
                        ),
                    )
                    awaitText(label(R.string.speech_no_words))
                    assertDarkTextPainted(label(R.string.speech_no_words))
                    capture("reader-voice-dark-failure.png")
                    compose.onNodeWithText(label(R.string.speech_retry)).assertIsDisplayed()
                    compose.onAllNodesWithText(disclosure).assertCountEquals(0)

                    // Existing stored content never gets buried in the optional disclosure.
                    db.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = clip.id,
                            state = TranscriptState.COMPLETE.code,
                            locale = "en-US",
                            engine = "fixture",
                            text = "Saved synthetic transcript",
                            updatedMs = 1,
                        ),
                    )
                    awaitText("Saved synthetic transcript")
                    assertDarkTextPainted("Saved synthetic transcript")
                    assertDarkTextPainted(label(R.string.speech_ready))
                    capture("reader-voice-dark-saved.png")
                    compose.onAllNodesWithText(disclosure).assertCountEquals(0)
                    assertEquals(0, remoteCalls.get())
                } finally {
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                    controller.close()
                    gate.close()
                    scope.cancel()
                }
            }
        }
}
