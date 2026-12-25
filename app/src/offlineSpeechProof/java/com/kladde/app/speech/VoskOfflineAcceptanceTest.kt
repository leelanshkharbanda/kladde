package com.kladde.app.speech

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.TranscriptEntity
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class VoskOfflineAcceptanceTest {
    private data class Proof(
        val pack: VoskPack,
        val recording: SpeechRecording,
        val attempt: String,
    ) {
        fun encode() = listOf(pack.locale, recording.entryId, recording.mediaId, attempt).joinToString("\t")
    }

    private val expected = mapOf(VoskPack.English to "station", VoskPack.German to "Bahnhof")

    @Test
    fun realOfflineModelsProduceDurableSearchResults() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val target = instrumentation.targetContext
            val arguments = InstrumentationRegistry.getArguments()
            check(arguments.getString("syntheticOfflineFixture") == "enabled")
            val generation = UUID.fromString(arguments.getString("fixtureGeneration")).toString()
            val reopen =
                when (arguments.getString("phase")) {
                    "recognize" -> false
                    "reopen" -> true
                    else -> error("Pass exactly one offline proof phase")
                }

            fun assertOffline() = assertEquals(1, Settings.Global.getInt(target.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
            assertOffline()
            val audits = VoskAuditCatalog(target.assets).auditedModels().associateBy(AuditedVoskArchive::pack)
            assertEquals(expected.keys, audits.keys)
            val root = File(target.noBackupFilesDir, "vosk-proof-$generation")
            if (reopen) check(root.isDirectory) else check(root.mkdir())
            val receipt = File(root, "readback.tsv")
            val modelRoot = File(root, "models")
            // Deterministic key for this disposable, UUID-isolated test generation. Not a production credential.
            val key = MessageDigest.getInstance("SHA-256").digest("vosk-test-only:$generation".encodeToByteArray())
            val vault = VaultSession(generation, key)
            key.fill(0)
            var keepForReopen = false
            try {
                val database =
                    KladdeDatabaseFactory.openForSession(
                        target,
                        vault,
                        if (reopen) VaultOpenMode.EXISTING else VaultOpenMode.CREATE,
                    )
                val engine =
                    VoskOfflineEngine { pack ->
                        VerifiedVoskPack.verify(pack, modelRoot, audits.getValue(pack).files)
                    }
                val recognizer = LocalTranscriptions(vault, database, engine)
                val search = SearchRepository(database, vault)
                if (reopen) {
                    val lines = receipt.readLines()
                    assertEquals(3, lines.size)
                    assertNotEquals("Verification must run in a new process", lines.first().toInt(), Process.myPid())
                    for (line in lines.drop(1)) {
                        val fields = line.split('\t')
                        assertEquals(4, fields.size)
                        val pack = checkNotNull(VoskPack.forLocale(fields[0]))
                        val proof = Proof(pack, SpeechRecording(fields[1], fields[2]), fields[3])
                        assertCompleted(database, search, proof)
                        assertEquals(SpeechStart.AlreadyComplete, recognizer.start(proof.recording, pack.locale))
                        assertCompleted(database, search, proof)
                    }
                } else {
                    val importer = VoskModelImport(modelRoot)
                    val proofs = ArrayList<Proof>(2)
                    for ((pack, word) in expected) {
                        val audit = audits.getValue(pack)
                        val wav =
                            instrumentation.context.assets
                                .open("vosk-proof/${pack.locale}.wav")
                                .use { it.readNBytes(160_001) }
                        assertTrue(wav.size in 46..160_000)
                        val recording = publishAudio(database, wav)
                        assertTrue(search.search(SearchRequest(word)).matches.isEmpty())
                        assertTrue(recognizer.start(recording, pack.locale) is SpeechStart.NeedsModel)
                        assertNull(database.mediaDao().getTranscript(recording.mediaId))
                        assertTrue(
                            importer.import(audit) {
                                instrumentation.context.assets.open("vosk-proof/${pack.release}.zip")
                            } is ModelImportResult.Ready,
                        )
                        val startedAt = SystemClock.elapsedRealtime()
                        val started = start(recognizer, recording, pack)
                        val result = terminal(database, recording)
                        val proof = Proof(pack, recording, started.attempt.id)
                        assertEquals("Real offline ${pack.locale} decoder", TranscriptState.COMPLETE.code, result.state)
                        assertCompleted(database, search, proof)
                        val playback = database.media.openMedia(recording.mediaId) as MediaReadResult.Ready
                        assertArrayEquals(wav, playback.stream.use { it.readBytes() })
                        Log.i(
                            "K36OfflineProof",
                            "${pack.release} ${pack.locale}: " +
                                "elapsedMs=${SystemClock.elapsedRealtime() - startedAt} pssKiB=${Debug.getPss()}",
                        )
                        proofs += proof
                        if (pack == VoskPack.English) {
                            val unsupported = wav.copyOf()
                            ByteBuffer.wrap(unsupported).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 8000)
                            val wrong = publishAudio(database, unsupported)
                            start(recognizer, wrong, pack)
                            val failed = terminal(database, wrong)
                            assertEquals(TranscriptState.FAILED.code, failed.state)
                            assertEquals(SpeechFailure.UnsupportedInput.code, failed.errorCode)
                            assertNull(failed.text)
                        }
                    }
                    receipt.writeText(
                        listOf(Process.myPid().toString(), *proofs.map(Proof::encode).toTypedArray()).joinToString("\n") + "\n",
                    )
                }
                assertOffline()
                keepForReopen = !reopen
            } finally {
                vault.close()
                if (!keepForReopen) {
                    target.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                    File(target.noBackupFilesDir, "media/$generation").deleteRecursively()
                    root.deleteRecursively()
                }
            }
        }

    private suspend fun start(
        speech: LocalTranscriptions,
        recording: SpeechRecording,
        pack: VoskPack,
    ): SpeechStart.Started =
        withTimeout(15_000) {
            var result = speech.start(recording, pack.locale)
            while (result == SpeechStart.Busy) {
                delay(10)
                result = speech.start(recording, pack.locale)
            }
            result as SpeechStart.Started
        }

    private suspend fun terminal(
        database: KladdeDatabase,
        recording: SpeechRecording,
    ): TranscriptEntity =
        withTimeout(130_000) {
            checkNotNull(
                database.mediaDao().observeTranscript(recording.mediaId).first {
                    it?.state == TranscriptState.COMPLETE.code || it?.state == TranscriptState.FAILED.code
                },
            )
        }

    private suspend fun assertCompleted(
        database: KladdeDatabase,
        search: SearchRepository,
        proof: Proof,
    ) {
        val row = checkNotNull(database.mediaDao().getTranscript(proof.recording.mediaId))
        assertEquals(TranscriptState.COMPLETE.code, row.state)
        assertEquals(proof.pack.locale, row.locale)
        assertEquals(proof.attempt, row.attemptId)
        val word = expected.getValue(proof.pack)
        val hits = search.search(SearchRequest(word)).matches
        assertEquals(listOf(proof.recording.entryId), hits.map { it.entryId })
        assertEquals(
            SearchExcerptSource.Recording(proof.recording.mediaId),
            search
                .excerpts(word, hits)
                .getValue(proof.recording.entryId)
                .single()
                .source,
        )
    }

    private suspend fun publishAudio(
        database: KladdeDatabase,
        wav: ByteArray,
    ): SpeechRecording {
        val entries = EntriesRepository(database)
        val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T10:00:00Z"), ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val samples = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getInt(40) / 2L
        val clip =
            database.media.importAudio(
                MediaOwner.Draft(draft.stamp.id.value),
                wav.inputStream(),
                samples * 1000 / RecordingPcm.SAMPLE_RATE,
                RecordingPcm.WAV_MIME,
            )
        val ready = checkNotNull(entries.recover(DraftSlot.New))
        val published = entries.publish(ready.stamp) as PublishResult.Published
        return SpeechRecording(published.entryId, clip.id)
    }
}
