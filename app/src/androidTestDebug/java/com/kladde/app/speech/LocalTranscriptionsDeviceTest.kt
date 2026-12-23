package com.kladde.app.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.TranscriptState
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.search.SearchExcerptSource
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

@RunWith(AndroidJUnit4::class)
class LocalTranscriptionsDeviceTest {
    @Test
    fun aCancelledAttemptCannotPublishAndOnlyThePublishedClipRetryEntersSearch() =
        runBlocking {
            SpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(database)
                val fake = ExplicitFixtureDecoder()
                val speech = LocalTranscriptions(fixture.vault, database, fake)
                val index = SearchRepository(database, fixture.vault)
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T10:00:00Z"), ZoneOffset.UTC)
                val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                val bytes = generatedSilence()
                val clip =
                    database.media.importAudio(
                        MediaOwner.Draft(draft.stamp.id.value),
                        bytes.inputStream(),
                        10,
                        RecordingPcm.WAV_MIME,
                    )
                assertEquals(SpeechStart.UnsupportedRecording, speech.start(SpeechRecording("not-published", clip.id), "en-US"))
                val ready = checkNotNull(entries.recover(DraftSlot.New))
                val saved = entries.publish(ready.stamp) as PublishResult.Published
                val recording = SpeechRecording(saved.entryId, clip.id)

                val before = speech.start(recording, "en-US") as SpeechStart.Started
                val abandonedResult = withTimeout(8_000) { fake.calls.receive() }
                assertEquals(TranscriptState.RUNNING.code, database.mediaDao().getTranscript(clip.id)?.state)
                assertTrue(speech.cancel(before.attempt))
                abandonedResult.complete("stale fixture")
                val cancelled = checkNotNull(database.mediaDao().getTranscript(clip.id))
                assertEquals(TranscriptState.CANCELLED.code, cancelled.state)
                assertNull(cancelled.text)
                assertTrue(index.search(SearchRequest("stale")).matches.isEmpty())

                val retry =
                    withTimeout(8_000) {
                        var result = speech.start(recording, "en-US")
                        while (result == SpeechStart.Busy) {
                            delay(10)
                            result = speech.start(recording, "en-US")
                        }
                        result as SpeechStart.Started
                    }
                val completedResult = withTimeout(8_000) { fake.calls.receive() }
                completedResult.complete("station")
                val complete =
                    withTimeout(8_000) {
                        database.mediaDao().observeTranscript(clip.id).first { it?.state == TranscriptState.COMPLETE.code }
                    }
                assertEquals(retry.attempt.id, complete?.attemptId)
                val matches = index.search(SearchRequest("station")).matches
                assertEquals(listOf(saved.entryId), matches.map { it.entryId })
                assertEquals(
                    SearchExcerptSource.Recording(clip.id),
                    index
                        .excerpts("station", matches)
                        .getValue(saved.entryId)
                        .single()
                        .source,
                )
                val playback = database.media.openMedia(clip.id) as MediaReadResult.Ready
                assertArrayEquals(bytes, playback.stream.use { it.readBytes() })
            }
        }

    @Test
    fun aFreshVaultReportsInterruptionAndOneRetrySurvivesReopen() =
        runBlocking {
            SpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val initial = fixture.open(VaultOpenMode.CREATE)
                val recording = publishAudio(initial)
                val retiredDecoder = ExplicitFixtureDecoder()
                val before = LocalTranscriptions(fixture.vault, initial, retiredDecoder)
                val interrupted = before.start(recording, "de-DE") as SpeechStart.Started
                val retiredResult = withTimeout(8_000) { retiredDecoder.calls.receive() }
                val reopened = fixture.open(VaultOpenMode.EXISTING)
                val decoder = ExplicitFixtureDecoder()
                val speech = LocalTranscriptions(fixture.vault, reopened, decoder)
                retiredResult.complete("abandoned fixture")
                assertEquals(SpeechStatus.Interrupted, speech.observe(recording).first())
                assertEquals(interrupted.attempt.id, reopened.mediaDao().getTranscript(recording.mediaId)?.attemptId)
                val retry = speech.start(recording, "de-DE") as SpeechStart.Started
                withTimeout(8_000) { decoder.calls.receive() }.complete("Bahnhof")
                val done =
                    withTimeout(8_000) {
                        reopened.mediaDao().observeTranscript(recording.mediaId).first { it?.state == TranscriptState.COMPLETE.code }
                    }
                assertEquals(retry.attempt.id, done?.attemptId)
                assertEquals("de-DE", done?.locale)
                val readback = fixture.open(VaultOpenMode.EXISTING)
                val index = SearchRepository(readback, fixture.vault)
                assertEquals(listOf(recording.entryId), index.search(SearchRequest("Bahnhof")).matches.map { it.entryId })
                assertTrue(index.search(SearchRequest("abandoned")).matches.isEmpty())
                assertEquals(
                    SpeechStart.AlreadyComplete,
                    LocalTranscriptions(fixture.vault, readback, ExplicitFixtureDecoder()).start(recording, "de-DE"),
                )
            }
        }

    @Test
    fun deletionRetiresTheLinkedRecordingBeforeTheDecoderCanComplete() =
        runBlocking {
            SpeechVault(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val recording = publishAudio(database)
                val decoder = ExplicitFixtureDecoder()
                val speech = LocalTranscriptions(fixture.vault, database, decoder)
                assertTrue(speech.start(recording, "en-US") is SpeechStart.Started)
                val result = withTimeout(8_000) { decoder.calls.receive() }
                val pending = checkNotNull(database.mediaDao().getTranscript(recording.mediaId))
                database.media.unlink(MediaOwner.Entry(recording.entryId), recording.mediaId)
                result.complete("deleted fixture")
                val readback =
                    withTimeout(8_000) {
                        var start = speech.start(recording, "en-US")
                        while (start == SpeechStart.Busy) {
                            delay(10)
                            start = speech.start(recording, "en-US")
                        }
                        start
                    }
                assertEquals(SpeechStart.UnsupportedRecording, readback)
                assertEquals(SpeechStatus.NoRecording, speech.observe(recording).first())
                assertEquals(pending, database.mediaDao().getTranscript(recording.mediaId))
                assertTrue(SearchRepository(database, fixture.vault).search(SearchRequest("deleted")).matches.isEmpty())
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

    private class SpeechVault(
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

        override fun close() {
            session?.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }

    private class ExplicitFixtureDecoder : OfflineSpeechEngine {
        override val id = "generated_fixture"
        val calls = Channel<CompletableDeferred<String>>(Channel.UNLIMITED)

        override suspend fun modelStatus(locale: String): LocalModelStatus = LocalModelStatus.Ready

        override suspend fun recognize(
            locale: String,
            recording: RecordingPcm,
        ): String {
            val buffer = ByteArray(320)
            assertEquals(320, recording.read(buffer))
            assertEquals(-1, recording.read(buffer))
            assertTrue(buffer.all { it == 0.toByte() })
            val result = CompletableDeferred<String>()
            calls.send(result)
            return result.await()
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
