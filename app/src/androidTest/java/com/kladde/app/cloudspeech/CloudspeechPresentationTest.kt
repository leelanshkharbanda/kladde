package com.kladde.app.cloudspeech

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import com.kladde.app.speech.SpeechAttempt
import com.kladde.app.speech.SpeechAttempts
import com.kladde.app.speech.SpeechFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CloudspeechPresentationTest {
    @get:Rule val compose = createComposeRule()

    private val sentinelKey = "sk-ui-sentinel-k37-masked-only"
    private val sampleWav = "RIFF\u0024\u0000\u0000\u0000WAVEfmt ".encodeToByteArray()

    @Test
    fun declineSendsNothingAndConfirmSendsOneClipWithMaskedKey() {
        val source = JournalSource.CLOUD_TRANSCRIPTION
        val gate =
            runBlocking {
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
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = UiFakeTranscriptStore(mapOf("clip-1" to sampleWav))
        val sent = AtomicInteger()
        val controller =
            CloudSpeechController(
                consent = gate,
                store = store,
                scope = scope,
                isVaultOpen = { true },
                transport =
                    CloudSpeechTransport { _, key ->
                        sent.incrementAndGet()
                        assertEquals(sentinelKey, String(key))
                        CloudSpeechResponse.Success("Station walk transcript")
                    },
            )
        try {
            compose.setContent {
                KladdeTheme {
                    VoiceTranscriptPanel(
                        mediaId = "clip-1",
                        clipNumber = 1,
                        durationMs = 4_000L,
                        controller = controller,
                    )
                }
            }
            val hostWindows = compose.runOnIdle { WindowInspector.getGlobalWindowViews().toSet() }
            compose.onNodeWithText("Use cloud transcription").performClick()
            compose.onNodeWithText("Transcribe recording online?").assertIsDisplayed()
            compose.runOnIdle {
                val dialog = WindowInspector.getGlobalWindowViews().single { it !in hostWindows }
                val flags = (dialog.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            compose.onNode(hasText("Confirm and transcribe") and hasAnyAncestor(isDialog())).assertIsNotEnabled()
            compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            assertEquals(0, sent.get())

            compose.onNodeWithText("Use cloud transcription").performClick()
            val keyFieldMatcher = hasSetTextAction() and hasAnyAncestor(isDialog())
            compose.onNode(keyFieldMatcher).performTextInput(sentinelKey)
            // Masked password field must declare password semantics and never expose raw key in display Text.
            assertEquals(
                1,
                compose
                    .onAllNodes(
                        keyFieldMatcher and SemanticsMatcher.keyIsDefined(SemanticsProperties.Password),
                    ).fetchSemanticsNodes()
                    .size,
            )
            val leaksInDisplayText =
                compose
                    .onAllNodes(
                        SemanticsMatcher("displayTextContainsSentinel") { node ->
                            node.config
                                .getOrElse(SemanticsProperties.Text) { emptyList() }
                                .any { it.text.contains(sentinelKey) }
                        },
                    ).fetchSemanticsNodes()
            assertTrue(leaksInDisplayText.isEmpty())
            val confirmStartMs = System.currentTimeMillis()
            compose.onNode(hasText("Confirm and transcribe") and hasAnyAncestor(isDialog())).performClick()

            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Station walk transcript").fetchSemanticsNodes().isNotEmpty()
            }
            val feedbackMs = System.currentTimeMillis() - confirmStartMs
            android.util.Log.i("K37Perf", "confirm_to_transcript_ms=$feedbackMs")
            assertTrue("Expected feedback within 500ms, got ${feedbackMs}ms", feedbackMs < 500L)
            compose.onNodeWithText("Station walk transcript").assertIsDisplayed()
            assertEquals(1, sent.get())
        } finally {
            controller.close()
            gate.close()
            scope.cancel()
        }
    }

    @Test
    fun revokingDuringDelayedResponseDiscardsLateTranscriptAndShowsCancelled() {
        val source = JournalSource.CLOUD_TRANSCRIPTION
        val gate =
            runBlocking {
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
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = UiFakeTranscriptStore(mapOf("clip-1" to sampleWav))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller =
            CloudSpeechController(
                consent = gate,
                store = store,
                scope = scope,
                isVaultOpen = { true },
                transport =
                    CloudSpeechTransport { _, _ ->
                        started.complete(Unit)
                        release.await()
                        CloudSpeechResponse.Success("Late text that must not appear")
                    },
            )
        try {
            compose.setContent {
                KladdeTheme {
                    VoiceTranscriptPanel(
                        mediaId = "clip-1",
                        clipNumber = 1,
                        durationMs = 4_000L,
                        controller = controller,
                    )
                }
            }
            compose.onNodeWithText("Use cloud transcription").performClick()
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(sentinelKey)
            compose.onNode(hasText("Confirm and transcribe") and hasAnyAncestor(isDialog())).performClick()
            runBlocking { started.await() }
            runBlocking { assertTrue(gate.setEnabled(source, false)) }
            release.complete(Unit)

            compose.waitUntil(5_000) {
                compose
                    .onAllNodesWithText("Cloud transcription cancelled. Your recording stays playable.")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertTrue(
                compose.onAllNodesWithText("Late text that must not appear").fetchSemanticsNodes().isEmpty(),
            )
        } finally {
            controller.close()
            gate.close()
            scope.cancel()
        }
    }

    @Test
    fun disabledSourceRoutesToSettingsAndOfflineShowsReason() {
        val source = JournalSource.CLOUD_TRANSCRIPTION
        var access = SourceAccess.DISABLED
        val gate =
            runBlocking {
                SourceConsentGate
                    .open(
                        object : SourceConsentStore {
                            override suspend fun enabled() = emptySet<JournalSource>()

                            override suspend fun write(
                                source: JournalSource,
                                enabled: Boolean,
                            ) = Unit
                        },
                    ) { access }
                    .also { it.setForeground(true) }
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = UiFakeTranscriptStore(mapOf("clip-1" to sampleWav))
        val settingsClicks = AtomicInteger()
        val controller =
            CloudSpeechController(
                consent = gate,
                store = store,
                scope = scope,
                isVaultOpen = { true },
                transport = CloudSpeechTransport { _, _ -> error("Must not send when disabled or offline") },
            )
        try {
            compose.setContent {
                KladdeTheme {
                    VoiceTranscriptPanel(
                        mediaId = "clip-1",
                        clipNumber = 1,
                        durationMs = 4_000L,
                        controller = controller,
                        onOpenSourceSettings = { settingsClicks.incrementAndGet() },
                    )
                }
            }
            compose.onNodeWithText("Use cloud transcription").performClick()
            assertEquals(1, settingsClicks.get())

            access = SourceAccess.UNAVAILABLE
            runBlocking { gate.setEnabled(source, true) }
            compose.waitUntil(5_000) {
                compose
                    .onAllNodesWithText(
                        "Offline. Cloud transcription is unavailable, and your recording stays playable locally.",
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
        } finally {
            controller.close()
            gate.close()
            scope.cancel()
        }
    }

    @Test
    fun cloudControlsStayHiddenDuringActiveLocalAttemptAndIsolateErrorCopy() {
        val source = JournalSource.CLOUD_TRANSCRIPTION
        val gate =
            runBlocking {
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
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = UiFakeTranscriptStore(mapOf("clip-1" to sampleWav))
        val controller =
            CloudSpeechController(
                consent = gate,
                store = store,
                scope = scope,
                isVaultOpen = { true },
                transport = CloudSpeechTransport { _, _ -> error("Must not upload while local attempt runs") },
            )
        val localRunning =
            TranscriptEntity(
                mediaId = "clip-1",
                state = TranscriptState.RUNNING.code,
                locale = "en-US",
                engine = "vosk_local",
                attemptId = "local-1",
                updatedMs = 1L,
            )
        val localFailed =
            TranscriptEntity(
                mediaId = "clip-1",
                state = TranscriptState.FAILED.code,
                locale = "en-US",
                engine = "vosk_local",
                attemptId = "local-1",
                errorCode = SpeechFailure.NoSpeech.code,
                updatedMs = 2L,
            )
        val cloudFailed =
            TranscriptEntity(
                mediaId = "clip-1",
                state = TranscriptState.FAILED.code,
                locale = "en",
                engine = OPENAI_TRANSCRIPTION_ENGINE,
                attemptId = "cloud-1",
                errorCode = SpeechFailure.RejectedKey.code,
                updatedMs = 3L,
            )
        var resolvedLocalStatus: String? = "unset"
        var resolvedCloudStatus: String? = null
        try {
            compose.setContent {
                KladdeTheme {
                    resolvedLocalStatus = cloudTranscriptStatusText(localFailed, SourceAccess.READY)
                    resolvedCloudStatus = cloudTranscriptStatusText(cloudFailed, SourceAccess.READY)
                    CloudTranscriptControls(
                        mediaId = "clip-1",
                        clipNumber = 1,
                        durationMs = 4_000L,
                        controller = controller,
                        transcript = localRunning,
                        active = true,
                        localActive = true,
                        entryId = "entry-1",
                    )
                }
            }
            compose.waitForIdle()
            assertTrue(compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText("Use cloud transcription").fetchSemanticsNodes().isEmpty())
            assertNull(resolvedLocalStatus)
            assertEquals(
                "OpenAI rejected the API key. Check your key and retry. Your recording stays playable.",
                resolvedCloudStatus,
            )
        } finally {
            controller.close()
            gate.close()
            scope.cancel()
        }
    }
}

private class UiFakeTranscriptStore(
    private val audioByMediaId: Map<String, ByteArray>,
) : TranscriptAttemptStore {
    private val rows = MutableStateFlow<Map<String, TranscriptEntity>>(emptyMap())

    override fun observeTranscript(mediaId: String): Flow<TranscriptEntity?> = rows.map { it[mediaId] }

    override suspend fun beginAttempt(attempt: SpeechAttempt): Boolean {
        val mediaId = attempt.recording.mediaId
        if (mediaId !in audioByMediaId) return false
        val queued = SpeechAttempts.queue(attempt, 1L)
        val running = SpeechAttempts.start(queued, attempt, 1L) ?: return false
        rows.value = rows.value + (mediaId to running)
        return true
    }

    override suspend fun readAudioBytes(mediaId: String): ByteArray? = audioByMediaId[mediaId]?.copyOf()

    override suspend fun completeAttempt(
        attempt: SpeechAttempt,
        text: String,
        stillAuthorized: () -> Boolean,
    ): Boolean {
        if (!stillAuthorized()) return false
        val mediaId = attempt.recording.mediaId
        val next = SpeechAttempts.complete(rows.value[mediaId], attempt, text, 2L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }

    override suspend fun failAttempt(
        attempt: SpeechAttempt,
        error: SpeechFailure,
    ): Boolean {
        val mediaId = attempt.recording.mediaId
        val next = SpeechAttempts.fail(rows.value[mediaId], attempt, error, 2L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }

    override suspend fun cancelAttempt(attempt: SpeechAttempt): Boolean {
        val mediaId = attempt.recording.mediaId
        val next = SpeechAttempts.cancel(rows.value[mediaId], attempt, 2L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }
}
