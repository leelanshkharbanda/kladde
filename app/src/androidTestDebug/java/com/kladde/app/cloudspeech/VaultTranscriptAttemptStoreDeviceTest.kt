package com.kladde.app.cloudspeech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.TranscriptState
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.media.MediaOwner
import com.kladde.app.search.SearchExcerptSource
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.speech.LocalModelStatus
import com.kladde.app.speech.LocalTranscriptions
import com.kladde.app.speech.OfflineSpeechEngine
import com.kladde.app.speech.RecordingPcm
import com.kladde.app.speech.SpeechAttempt
import com.kladde.app.speech.SpeechFailure
import com.kladde.app.speech.SpeechRecording
import com.kladde.app.speech.SpeechStart
import com.kladde.app.speech.SpeechStatus
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class VaultTranscriptAttemptStoreDeviceTest {
    private val sentinelKey = "sk-room-sentinel-k37-never-persist"

    @Test
    fun enforcesMediaLinkClearsStaleSearchAndIndexesNewTranscript() =
        runBlocking {
            CloudSpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val recording = publishAudio(database)
                val store = VaultTranscriptAttemptStore(database, fixture.vault)
                val search = SearchRepository(database, fixture.vault)

                // Unlinked / wrong-entry / missing mediaId must be rejected.
                val missing =
                    SpeechAttempt(
                        SpeechRecording(recording.entryId, "missing-media"),
                        "a-missing",
                        "en",
                        OPENAI_TRANSCRIPTION_ENGINE,
                    )
                assertFalse(store.beginAttempt(missing))
                val wrongEntry =
                    SpeechAttempt(
                        SpeechRecording("other-entry", recording.mediaId),
                        "a-wrong-entry",
                        "en",
                        OPENAI_TRANSCRIPTION_ENGINE,
                    )
                assertFalse(store.beginAttempt(wrongEntry))
                assertNull(database.mediaDao().getTranscript(recording.mediaId))

                // Linked WAV audio begins, reads exact bytes, completes, and enters search index.
                val firstAttempt = SpeechAttempt(recording, "cloud-1", "en", OPENAI_TRANSCRIPTION_ENGINE)
                assertTrue(store.beginAttempt(firstAttempt))
                val readBytes = checkNotNull(store.readAudioBytes(recording.mediaId))
                assertArrayEquals(generatedSilence(), readBytes)
                assertTrue(store.completeAttempt(firstAttempt, "amber lantern", stillAuthorized = { true }))
                assertEquals(
                    listOf(recording.entryId),
                    search.search(SearchRequest("amber")).matches.map { it.entryId },
                )
                assertEquals(
                    SearchExcerptSource.Recording(recording.mediaId),
                    search
                        .excerpts("amber", search.search(SearchRequest("amber")).matches)
                        .getValue(recording.entryId)
                        .single()
                        .source,
                )

                // Starting a second attempt clears the stale transcript from the search index immediately.
                val secondAttempt = SpeechAttempt(recording, "cloud-2", "en", OPENAI_TRANSCRIPTION_ENGINE)
                assertTrue(store.beginAttempt(secondAttempt))
                assertTrue(search.search(SearchRequest("amber")).matches.isEmpty())
                val running = checkNotNull(database.mediaDao().getTranscript(recording.mediaId))
                assertEquals(TranscriptState.RUNNING.code, running.state)
                assertNull(running.text)

                // Completing the second attempt indexes the new text only.
                assertTrue(store.completeAttempt(secondAttempt, "cobalt bridge", stillAuthorized = { true }))
                assertTrue(search.search(SearchRequest("amber")).matches.isEmpty())
                assertEquals(
                    listOf(recording.entryId),
                    search.search(SearchRequest("cobalt")).matches.map { it.entryId },
                )

                // Unlinking the recording blocks completion of an in-flight attempt and leaves search clean.
                val thirdAttempt = SpeechAttempt(recording, "cloud-3", "en", OPENAI_TRANSCRIPTION_ENGINE)
                assertTrue(store.beginAttempt(thirdAttempt))
                assertTrue(search.search(SearchRequest("cobalt")).matches.isEmpty())
                database.media.unlink(MediaOwner.Entry(recording.entryId), recording.mediaId)
                assertFalse(store.completeAttempt(thirdAttempt, "unlinked text", stillAuthorized = { true }))
                assertTrue(search.search(SearchRequest("unlinked")).matches.isEmpty())
            }
        }

    @Test
    fun enforcesMutualExclusionBetweenLocalSpeechAndCloudAttemptStore() =
        runBlocking {
            CloudSpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val recording = publishAudio(database)
                val decoder = HoldingOfflineDecoder()
                lateinit var local: LocalTranscriptions
                lateinit var store: VaultTranscriptAttemptStore
                val cloudActiveId =
                    java.util.concurrent.atomic
                        .AtomicReference<String?>(null)

                local =
                    LocalTranscriptions(
                        vault = fixture.vault,
                        database = database,
                        engine = decoder,
                        isExternalAttemptActive = { mediaId, attemptId ->
                            mediaId == recording.mediaId &&
                                cloudActiveId.get() != null &&
                                (attemptId == null || attemptId == cloudActiveId.get())
                        },
                    )
                store =
                    VaultTranscriptAttemptStore(
                        database = database,
                        vault = fixture.vault,
                        isExternalAttemptActive = { mediaId -> local.hasActiveAttempt(mediaId) },
                    )

                // 1. Local active blocks cloud store.beginAttempt without overwriting the local row.
                val localStart = local.start(recording, "en-US") as SpeechStart.Started
                val localGate = withTimeout(8_000) { decoder.calls.receive() }
                val cloudWhileLocal = SpeechAttempt(recording, "cloud-blocked", "en", OPENAI_TRANSCRIPTION_ENGINE)
                assertFalse(store.beginAttempt(cloudWhileLocal))
                val activeLocalRow = checkNotNull(database.mediaDao().getTranscript(recording.mediaId))
                assertEquals(localStart.attempt.id, activeLocalRow.attemptId)
                assertEquals(TranscriptState.RUNNING.code, activeLocalRow.state)
                assertTrue(local.cancel(localStart.attempt))
                localGate.complete("cancelled local")
                withTimeout(8_000) {
                    while (local.hasActiveAttempt(recording.mediaId)) delay(10)
                }

                // 2. Cloud active blocks local.start and reports Recorded (not Interrupted) in observe.
                val cloudAttempt = SpeechAttempt(recording, "cloud-active", "en", OPENAI_TRANSCRIPTION_ENGINE)
                assertTrue(store.beginAttempt(cloudAttempt))
                cloudActiveId.set(cloudAttempt.id)
                assertEquals(SpeechStart.Busy, local.start(recording, "en-US"))
                val observed = local.observe(recording).first()
                assertTrue(observed is SpeechStatus.Recorded)
                assertEquals(cloudAttempt.id, (observed as SpeechStatus.Recorded).transcript.attemptId)
                assertTrue(store.failAttempt(cloudAttempt, SpeechFailure.RateLimited))
                cloudActiveId.set(null)
                assertEquals(SpeechFailure.RateLimited.code, database.mediaDao().getTranscript(recording.mediaId)?.errorCode)
            }
        }

    @Test
    fun controllerWithEncryptedRoomEnforcesConsentCancellationLateResultAfterLockAndNoSecretLeak() =
        runBlocking {
            CloudSpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val recording = publishAudio(database)
                val search = SearchRepository(database, fixture.vault)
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
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val sent = AtomicInteger()
                val store = VaultTranscriptAttemptStore(database, fixture.vault)
                val controller =
                    CloudSpeechController(
                        consent = gate,
                        store = store,
                        scope = scope,
                        isVaultOpen = { fixture.vault.isOpen },
                        transport =
                            CloudSpeechTransport { _, key ->
                                sent.incrementAndGet()
                                assertEquals(sentinelKey, String(key))
                                started.complete(Unit)
                                release.await()
                                CloudSpeechResponse.Success("late locked result")
                            },
                    )
                try {
                    // Cancel during delayed response discards late result and keeps vault clean.
                    val firstJob =
                        async {
                            controller.confirmAndTranscribe(
                                mediaId = recording.mediaId,
                                suppliedKey = sentinelKey.toCharArray(),
                                entryId = recording.entryId,
                            )
                        }
                    withTimeout(8_000) { started.await() }
                    controller.cancelAttempt(recording.mediaId)
                    release.complete(Unit)
                    assertEquals(CloudSpeechOutcome.Cancelled, firstJob.await())
                    val cancelledRow = checkNotNull(database.mediaDao().getTranscript(recording.mediaId))
                    assertEquals(TranscriptState.CANCELLED.code, cancelledRow.state)
                    assertNull(cancelledRow.text)
                    assertTrue(search.search(SearchRequest("late")).matches.isEmpty())
                    assertFalse(cancelledRow.toString().contains(sentinelKey))
                    assertTrue(search.search(SearchRequest(sentinelKey)).matches.isEmpty())
                    assertEquals(1, sent.get())

                    // Late result after vault lock must not write into DB.
                    val lockStarted = CompletableDeferred<Unit>()
                    val lockRelease = CompletableDeferred<Unit>()
                    val lockController =
                        CloudSpeechController(
                            consent = gate,
                            store = store,
                            scope = scope,
                            isVaultOpen = { fixture.vault.isOpen },
                            transport =
                                CloudSpeechTransport { _, _ ->
                                    lockStarted.complete(Unit)
                                    lockRelease.await()
                                    CloudSpeechResponse.Success("post lock leak")
                                },
                        )
                    try {
                        val lockJob =
                            async {
                                lockController.confirmAndTranscribe(
                                    mediaId = recording.mediaId,
                                    suppliedKey = sentinelKey.toCharArray(),
                                    entryId = recording.entryId,
                                )
                            }
                        withTimeout(8_000) { lockStarted.await() }
                        fixture.closeSession()
                        lockRelease.complete(Unit)
                        assertEquals(CloudSpeechOutcome.Cancelled, lockJob.await())
                        assertFalse(fixture.vault.isOpen)
                    } finally {
                        lockController.close()
                    }

                    // Reopen encrypted DB and verify post-lock result was never persisted and sentinel key never leaked.
                    val reopened = fixture.open(VaultOpenMode.EXISTING)
                    val persisted = reopened.mediaDao().getTranscript(recording.mediaId)
                    assertFalse(persisted?.text?.contains("post lock leak") == true)
                    assertFalse(persisted.toString().contains(sentinelKey))
                    val reopenedSearch = SearchRepository(reopened, fixture.vault)
                    assertTrue(reopenedSearch.search(SearchRequest("post")).matches.isEmpty())
                    assertTrue(reopenedSearch.search(SearchRequest(sentinelKey)).matches.isEmpty())
                } finally {
                    controller.close()
                    gate.close()
                    scope.cancel()
                }
            }
        }

    private suspend fun publishAudio(database: KladdeDatabase): SpeechRecording {
        val entries = EntriesRepository(database)
        val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T10:00:00Z"), ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val clip =
            database.media.importAudio(
                MediaOwner.Draft(draft.stamp.id.value),
                generatedSilence().inputStream(),
                10,
                RecordingPcm.WAV_MIME,
            )
        val ready = checkNotNull(entries.recover(DraftSlot.New))
        val saved = entries.publish(ready.stamp) as PublishResult.Published
        return SpeechRecording(saved.entryId, clip.id)
    }

    private class HoldingOfflineDecoder : OfflineSpeechEngine {
        override val id = "holding_fixture"
        val calls = Channel<CompletableDeferred<String>>(Channel.UNLIMITED)

        override suspend fun modelStatus(locale: String): LocalModelStatus = LocalModelStatus.Ready

        override suspend fun recognize(
            locale: String,
            recording: RecordingPcm,
        ): String {
            val result = CompletableDeferred<String>()
            calls.send(result)
            return result.await()
        }
    }

    private class CloudSpeechVault(
        private val context: Context,
    ) : Closeable {
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var session: VaultSession? = null
        val vault: VaultSession get() = checkNotNull(session)

        suspend fun open(mode: VaultOpenMode): KladdeDatabase {
            session?.close()
            val opened = VaultSession(generation, key).also { session = it }
            return KladdeDatabaseFactory.openForSession(context, opened, mode)
        }

        fun closeSession() {
            session?.close()
        }

        override fun close() {
            session?.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }

    private fun generatedSilence(): ByteArray =
        ByteBuffer
            .allocate(364)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".encodeToByteArray())
            .putInt(356)
            .put("WAVEfmt ".encodeToByteArray())
            .putInt(16)
            .putShort(1.toShort())
            .putShort(1.toShort())
            .putInt(16_000)
            .putInt(32_000)
            .putShort(2.toShort())
            .putShort(16.toShort())
            .put("data".encodeToByteArray())
            .putInt(320)
            .put(ByteArray(320))
            .array()
}
