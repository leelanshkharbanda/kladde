package com.kladde.app.cloudspeech

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.speech.SpeechAttempt
import com.kladde.app.speech.SpeechAttempts
import com.kladde.app.speech.SpeechFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class CloudspeechContractTest {
    private val sentinelKey = "sk-sentinel-kladde-k37-never-leak-98765"
    private val sampleWav = "RIFF\u0024\u0000\u0000\u0000WAVEfmt ".encodeToByteArray()

    @Test
    fun confirmedUploadSendsExactlyOneClipAndCommitsTranscriptWithoutLeakingKey() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav, "clip-2" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val received = mutableListOf<CloudSpeechRequest>()
            val transport =
                CloudSpeechTransport { req, key ->
                    received += req
                    assertEquals(sentinelKey, String(key))
                    CloudSpeechResponse.Success("Synthetic station note")
                }
            val sessionKey = CloudSpeechSessionKey()
            val controller =
                CloudSpeechController(
                    consent = gate,
                    store = store,
                    scope = scope,
                    isVaultOpen = { true },
                    transport = transport,
                    sessionKey = sessionKey,
                    attemptIds = { "attempt-1" },
                )
            try {
                val outcome = controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray(), language = "en")
                assertEquals(CloudSpeechOutcome.Completed("attempt-1"), outcome)
                assertEquals(1, received.size)
                assertEquals(GENERIC_UPLOAD_FILENAME, received.single().filename)
                assertEquals(OPENAI_TRANSCRIPTION_MODEL, received.single().model)
                assertEquals("en", received.single().language)

                val saved = store.current("clip-1")
                assertNotNull(saved)
                assertEquals(TranscriptState.COMPLETE.code, saved?.state)
                assertEquals("Synthetic station note", saved?.text)
                assertEquals("attempt-1", saved?.attemptId)
                assertNull(store.current("clip-2"))

                // Sentinel key must never appear in persisted transcript, store state, or diagnostics strings.
                assertFalse(sessionKey.toString().contains(sentinelKey))
                assertFalse(received.single().toString().contains(sentinelKey))
                assertFalse(saved.toString().contains(sentinelKey))
                assertFalse(CloudSpeechResponse.Success("Synthetic station note").toString().contains("Synthetic station note"))
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun disabledSourceOrMissingKeySendsNothing() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = emptySet())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val calls = AtomicInteger()
            val controller =
                CloudSpeechController(
                    consent = gate,
                    store = store,
                    scope = scope,
                    isVaultOpen = { true },
                    transport =
                        CloudSpeechTransport { _, _ ->
                            calls.incrementAndGet()
                            CloudSpeechResponse.Success("Should never run")
                        },
                )
            try {
                assertEquals(
                    CloudSpeechOutcome.NotAuthorized,
                    controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray()),
                )
                assertEquals(0, calls.get())
                assertNull(store.current("clip-1"))

                gate.setEnabled(JournalSource.CLOUD_TRANSCRIPTION, true)
                controller.clearSessionKey()
                assertEquals(
                    CloudSpeechOutcome.MissingKey,
                    controller.confirmAndTranscribe("clip-1", suppliedKey = "   ".toCharArray()),
                )
                assertEquals(0, calls.get())
                assertNull(store.current("clip-1"))
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun revokingConsentDuringDelayedResponseDiscardsLateResultAndKeepsAudio() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val sessionKey = CloudSpeechSessionKey()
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
                            CloudSpeechResponse.Success("Late response that must be discarded")
                        },
                    sessionKey = sessionKey,
                    attemptIds = { "attempt-delayed" },
                )
            try {
                val pending =
                    async {
                        controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray())
                    }
                started.await()
                assertTrue(gate.setEnabled(JournalSource.CLOUD_TRANSCRIPTION, false))
                release.complete(Unit)

                assertEquals(CloudSpeechOutcome.Cancelled, pending.await())
                assertFalse(sessionKey.hasKey)
                val row = store.current("clip-1")
                assertEquals(TranscriptState.CANCELLED.code, row?.state)
                assertNull(row?.text)
                assertNull(row?.errorCode)
                assertArrayEquals(sampleWav, store.readAudioBytes("clip-1"))
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun lockingVaultDuringDelayedResponseCancelsCallWipesKeyAndDiscardsLateResult() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val vaultOpen = AtomicBoolean(true)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val sessionKey = CloudSpeechSessionKey()
            val controller =
                CloudSpeechController(
                    consent = gate,
                    store = store,
                    scope = scope,
                    isVaultOpen = { vaultOpen.get() },
                    transport =
                        CloudSpeechTransport { _, _ ->
                            started.complete(Unit)
                            release.await()
                            CloudSpeechResponse.Success("Late post-lock response")
                        },
                    sessionKey = sessionKey,
                    attemptIds = { "attempt-lock" },
                )
            try {
                val pending =
                    async {
                        controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray())
                    }
                started.await()
                vaultOpen.set(false)
                controller.close()
                release.complete(Unit)

                assertEquals(CloudSpeechOutcome.Cancelled, pending.await())
                assertFalse(sessionKey.hasKey)
                assertNull(sessionKey.useKey { it })
                assertTrue(store.current("clip-1")?.state != TranscriptState.COMPLETE.code)
            } finally {
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun supersededAttemptCannotCommitStaleCloudResult() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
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
                            CloudSpeechResponse.Success("Stale cloud text")
                        },
                    attemptIds = { "cloud-attempt-1" },
                )
            try {
                val pending =
                    async {
                        controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray())
                    }
                started.await()
                // Simulate another attempt (e.g., future local K36 attempt) superseding attempt_id.
                store.supersede("clip-1", "local-attempt-2", "Local text")
                release.complete(Unit)

                assertEquals(CloudSpeechOutcome.Cancelled, pending.await())
                assertEquals("local-attempt-2", store.current("clip-1")?.attemptId)
                assertEquals("Local text", store.current("clip-1")?.text)
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun doubleTapReturnsAlreadyRunningWithoutDuplicateRequest() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val calls = AtomicInteger()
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
                            calls.incrementAndGet()
                            started.complete(Unit)
                            release.await()
                            CloudSpeechResponse.Success("Single flight transcript")
                        },
                    attemptIds = { "attempt-single" },
                )
            try {
                val first = async { controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray()) }
                started.await()
                val second = controller.confirmAndTranscribe("clip-1")
                assertEquals(CloudSpeechOutcome.AlreadyRunning, second)
                release.complete(Unit)
                assertEquals(CloudSpeechOutcome.Completed("attempt-single"), first.await())
                assertEquals(1, calls.get())
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun openAiClientBuildsMinimalMultipartRequestAndDistinguishesErrorsWithoutRetries() =
        runBlocking {
            // Reject non-HTTPS endpoints.
            val nonHttpsFailed =
                runCatching {
                    OpenAiTranscriptionClient(endpoint = "http://api.openai.com/v1/audio/transcriptions".toHttpUrl())
                }.isFailure
            assertTrue(nonHttpsFailed)

            var capturedAuth: String? = null
            var capturedBodyText = ""
            val callCount = AtomicInteger()

            fun clientReturning(
                code: Int,
                jsonBody: String,
                throwIo: IOException? = null,
            ): OpenAiTranscriptionClient {
                val okHttp =
                    OpenAiTranscriptionClient
                        .defaultClient()
                        .newBuilder()
                        .addInterceptor { chain ->
                            callCount.incrementAndGet()
                            val req = chain.request()
                            capturedAuth = req.header("Authorization")
                            val sink = Buffer()
                            req.body?.writeTo(sink)
                            capturedBodyText = sink.readUtf8()
                            if (throwIo != null) throw throwIo
                            Response
                                .Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(code)
                                .message("Synthetic")
                                .body(jsonBody.toResponseBody("application/json".toMediaType()))
                                .build()
                        }.build()
                return OpenAiTranscriptionClient(client = okHttp)
            }

            val req = CloudSpeechRequest(sampleWav, "audio/wav", OPENAI_TRANSCRIPTION_MODEL, language = "de")
            val ok = clientReturning(200, """{"text":"  Bahnhof heute  "}""").transcribe(req, sentinelKey.toCharArray())
            assertTrue(ok is CloudSpeechResponse.Success)
            assertEquals("Bahnhof heute", (ok as CloudSpeechResponse.Success).text)
            assertEquals("Bearer $sentinelKey", capturedAuth)
            assertTrue(capturedBodyText.contains("name=\"file\"; filename=\"recording.wav\""))
            assertTrue(capturedBodyText.contains("name=\"model\""))
            assertTrue(capturedBodyText.contains(OPENAI_TRANSCRIPTION_MODEL))
            assertTrue(capturedBodyText.contains("name=\"response_format\""))
            assertTrue(capturedBodyText.contains("name=\"language\""))
            assertTrue(capturedBodyText.contains("de"))
            assertEquals(1, callCount.get())

            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.RejectedKey),
                clientReturning(401, """{"error":{"message":"bad key $sentinelKey"}}""").transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.RejectedKey),
                clientReturning(403, """{"error":"forbidden"}""").transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.RateLimited),
                clientReturning(429, """{"error":"rate limit"}""").transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.TimedOut),
                clientReturning(504, """{}""").transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.TimedOut),
                clientReturning(200, "", throwIo = SocketTimeoutException("read timed out")).transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.NetworkUnavailable),
                clientReturning(200, "", throwIo = IOException("offline")).transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed),
                clientReturning(302, "").transcribe(req, sentinelKey.toCharArray()),
            )
            assertEquals(
                CloudSpeechResponse.Failure(SpeechFailure.ProviderFailed),
                clientReturning(200, """{"text":"   "}""").transcribe(req, sentinelKey.toCharArray()),
            )
            // Confirm 1 HTTP attempt per call (9 total, zero automatic retries).
            assertEquals(9, callCount.get())
        }

    @Test
    fun activeLocalAttemptPreventsCloudUploadWithoutClobberingSharedRow() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val localActive = AtomicBoolean(true)
            val calls = AtomicInteger()
            store.seedActiveLocal("clip-1", "local-running-1")
            val controller =
                CloudSpeechController(
                    consent = gate,
                    store = store,
                    scope = scope,
                    isVaultOpen = { true },
                    transport =
                        CloudSpeechTransport { _, _ ->
                            calls.incrementAndGet()
                            CloudSpeechResponse.Success("Cloud transcript after local finishes")
                        },
                    attemptIds = { "cloud-after-local" },
                    isExternalAttemptActive = { mediaId -> mediaId == "clip-1" && localActive.get() },
                )
            try {
                assertEquals(
                    CloudSpeechOutcome.AlreadyRunning,
                    controller.confirmAndTranscribe(
                        mediaId = "clip-1",
                        suppliedKey = sentinelKey.toCharArray(),
                        entryId = "entry-1",
                    ),
                )
                assertEquals(0, calls.get())
                assertEquals("local-running-1", store.current("clip-1")?.attemptId)
                assertEquals(TranscriptState.RUNNING.code, store.current("clip-1")?.state)
                assertEquals("vosk_local", store.current("clip-1")?.engine)

                // Once local finishes, the same consent state allows a valid cloud attempt.
                localActive.set(false)
                assertEquals(
                    CloudSpeechOutcome.Completed("cloud-after-local"),
                    controller.confirmAndTranscribe(mediaId = "clip-1", entryId = "entry-1"),
                )
                assertEquals(1, calls.get())
                assertEquals("cloud-after-local", store.current("clip-1")?.attemptId)
                assertEquals(OPENAI_TRANSCRIPTION_ENGINE, store.current("clip-1")?.engine)
                assertEquals(TranscriptState.COMPLETE.code, store.current("clip-1")?.state)
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    @Test
    fun isAttemptActiveMatchesOnlyLiveCloudAttemptId() =
        runBlocking {
            val store = FakeTranscriptAttemptStore(mapOf("clip-1" to sampleWav))
            val gate = openGate(enabled = setOf(JournalSource.CLOUD_TRANSCRIPTION))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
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
                            CloudSpeechResponse.Success("Completed cloud text")
                        },
                    attemptIds = { "cloud-live-1" },
                )
            try {
                val pending =
                    async {
                        controller.confirmAndTranscribe("clip-1", suppliedKey = sentinelKey.toCharArray())
                    }
                started.await()
                assertTrue(controller.isAttemptActive("clip-1"))
                assertTrue(controller.isAttemptActive("clip-1", "cloud-live-1"))
                assertFalse(controller.isAttemptActive("clip-1", "stale-other-attempt"))
                assertFalse(controller.isAttemptActive("clip-2"))

                release.complete(Unit)
                assertEquals(CloudSpeechOutcome.Completed("cloud-live-1"), pending.await())
                assertFalse(controller.isAttemptActive("clip-1"))
                assertFalse(controller.isAttemptActive("clip-1", "cloud-live-1"))
            } finally {
                controller.close()
                gate.close()
                scope.cancel()
            }
        }

    private suspend fun openGate(enabled: Set<JournalSource>): SourceConsentGate {
        val current = enabled.toMutableSet()
        val store =
            object : SourceConsentStore {
                override suspend fun enabled() = current.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) current += source else current -= source
                }
            }
        return SourceConsentGate.open(store) { SourceAccess.READY }.also { it.setForeground(true) }
    }
}

private class FakeTranscriptAttemptStore(
    private val audioByMediaId: Map<String, ByteArray>,
) : TranscriptAttemptStore {
    private val rows = MutableStateFlow<Map<String, TranscriptEntity>>(emptyMap())

    fun current(mediaId: String): TranscriptEntity? = rows.value[mediaId]

    fun seedActiveLocal(
        mediaId: String,
        attemptId: String,
    ) {
        rows.value = rows.value + (
            mediaId to
                TranscriptEntity(
                    mediaId = mediaId,
                    state = TranscriptState.RUNNING.code,
                    locale = "en-US",
                    engine = "vosk_local",
                    attemptId = attemptId,
                    updatedMs = 50L,
                )
        )
    }

    fun supersede(
        mediaId: String,
        newAttemptId: String,
        text: String,
    ) {
        rows.value = rows.value + (
            mediaId to
                TranscriptEntity(
                    mediaId = mediaId,
                    state = TranscriptState.COMPLETE.code,
                    engine = "vosk_local",
                    text = text,
                    attemptId = newAttemptId,
                    updatedMs = 999L,
                )
        )
    }

    override fun observeTranscript(mediaId: String): Flow<TranscriptEntity?> = rows.map { it[mediaId] }

    override suspend fun beginAttempt(attempt: SpeechAttempt): Boolean {
        val mediaId = attempt.recording.mediaId
        if (mediaId !in audioByMediaId) return false
        val queued = SpeechAttempts.queue(attempt, 100L)
        val running = SpeechAttempts.start(queued, attempt, 100L) ?: return false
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
        val next = SpeechAttempts.complete(rows.value[mediaId], attempt, text, 200L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }

    override suspend fun failAttempt(
        attempt: SpeechAttempt,
        error: SpeechFailure,
    ): Boolean {
        val mediaId = attempt.recording.mediaId
        val next = SpeechAttempts.fail(rows.value[mediaId], attempt, error, 200L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }

    override suspend fun cancelAttempt(attempt: SpeechAttempt): Boolean {
        val mediaId = attempt.recording.mediaId
        val next = SpeechAttempts.cancel(rows.value[mediaId], attempt, 200L) ?: return false
        rows.value = rows.value + (mediaId to next)
        return true
    }
}
