package com.kladde.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.MainActivity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.detail.DetailAttachment
import com.kladde.app.detail.DetailRepository
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.PublishStep
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class VoiceMediaDeviceTest {
    @Test
    fun twoTakesRemoveOnePublishVoiceOnlyAndPlayTheExactRemainingDurationAfterReopen() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val records = EntriesRepository(db)
                val draft = checkNotNull(records.begin(DraftSlot.New))
                val notes = VaultVoiceNotes(db.media, fixture.session)
                val first = syntheticVoiceTone(320, 385.0).use { notes.attach(draft.stamp.id, it) }
                val kept = syntheticVoiceTone(1_100, 720.0).use { notes.attach(draft.stamp.id, it) }
                val both = checkNotNull(records.recover(DraftSlot.New))
                assertEquals(listOf(first.id, kept.id), both.stamp.mediaIds)
                val remaining = checkNotNull(records.orderAttachments(both.stamp, listOf(kept.id)))
                val posted = records.publish(remaining.stamp) as PublishResult.Published
                assertEquals("", db.entryDao().getById(posted.entryId)?.body)
                val rawBytes = File(fixture.mediaDir, kept.id).readBytes()
                assertFalse(rawBytes.take(4).toByteArray().contentEquals("RIFF".encodeToByteArray()))
                rawBytes.fill(0)
                fixture.closeSession()

                val reopened = fixture.open(VaultOpenMode.EXISTING)
                assertEquals(listOf(kept.id), reopened.mediaDao().getEntryMedia(posted.entryId).map { it.mediaId })
                assertEquals(mapOf(kept.id to 1_100L), reopened.media.voiceDurations(listOf(first.id, kept.id)))
                assertEquals(
                    listOf(DetailAttachment(kept.id, "audio", 1_100L)),
                    DetailRepository(reopened, fixture.session).read(posted.entryId)?.attachments,
                )
                val source = VaultVoiceNotes(reopened.media, fixture.session).open(kept.id)
                val player = MediaPlayer()
                try {
                    player.setDataSource(source)
                    player.prepare()
                    assertEquals(1_100, player.duration)
                    player.setVolume(0f, 0f)
                    player.start()
                    withTimeout(3_000) {
                        while (player.currentPosition < 100) delay(25)
                    }
                    player.pause()
                    player.seekTo(650L, MediaPlayer.SEEK_CLOSEST)
                    withTimeout(3_000) {
                        while (player.currentPosition < 600) delay(25)
                    }
                } finally {
                    player.release()
                    source.close()
                }
                val lockSource = VaultVoiceNotes(reopened.media, fixture.session).open(kept.id)
                fixture.closeSession()
                assertEquals(-1L, lockSource.getSize())
                assertEquals(-1, lockSource.readAt(0, ByteArray(12), 0, 12))
            }
        }

    @Test
    fun fullStorageDoesNotModifyTextOrPriorVoiceAndSameTakeCanBeRetried() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val original = checkNotNull(entries.begin(DraftSlot.New))
                val draft =
                    checkNotNull(
                        entries.autosave(original.stamp.id, original.stamp.revision + 1, original.payload.copy(body = "fixture sentinel")),
                    )
                val notes = VaultVoiceNotes(db.media, fixture.session)
                val prior = syntheticVoiceTone(230, 385.0).use { notes.attach(draft.stamp.id, it) }
                syntheticVoiceTone(525, 550.0).use { next ->
                    db.media.onPublishStep = { if (it == PublishStep.STAGING) throw IOException("synthetic insufficient storage") }
                    assertTrue(runCatching { notes.attach(draft.stamp.id, next) }.exceptionOrNull() is IOException)
                    val afterFailure = checkNotNull(entries.recover(DraftSlot.New))
                    assertEquals(listOf(prior.id), afterFailure.stamp.mediaIds)
                    assertEquals("fixture sentinel", afterFailure.payload.body)
                    db.media.onPublishStep = {}
                    val retried = notes.attach(draft.stamp.id, next)
                    assertEquals(525L, retried.durationMs)
                    assertEquals(listOf(prior.id, retried.id), entries.recover(DraftSlot.New)?.stamp?.mediaIds)
                }
            }
        }

    @Test
    fun syntheticPlatformMediaRecorderMp4ImportsAndReadsWithTheRealContainerBrand() =
        runBlocking {
            val arguments = InstrumentationRegistry.getArguments()
            assumeTrue(arguments.getString("kladdeSyntheticMic") == "verified-silent-guest")
            assertTrue(Build.FINGERPRINT.contains("/emu64a16k:"))
            val context = ApplicationProvider.getApplicationContext<Context>()
            assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            val sample = File.createTempFile("synthetic-recorder-", ".m4a", context.cacheDir)
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    val recorder = MediaRecorder(context)
                    try {
                        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        recorder.setOutputFile(sample.absolutePath)
                        recorder.prepare()
                        recorder.start()
                        delay(550)
                        recorder.stop()
                    } finally {
                        recorder.release()
                    }
                }
                val duration =
                    MediaMetadataRetriever().use { media ->
                        media.setDataSource(sample.absolutePath)
                        media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    }
                assertTrue(duration != null && duration > 0)
                val bytes = sample.inputStream().use { it.readNBytes(16) }
                assertEquals(16, bytes.size)
                assertEquals("ftyp", String(bytes, 4, 4, Charsets.US_ASCII))
                val brand = String(bytes, 8, 4, Charsets.US_ASCII)
                Fixture().use { fixture ->
                    val db = fixture.open(VaultOpenMode.CREATE)
                    val draft = checkNotNull(EntriesRepository(db).begin(DraftSlot.New))
                    val row =
                        sample.inputStream().use {
                            db.media.importAudio(MediaOwner.Draft(draft.stamp.id.value), it, checkNotNull(duration), "audio/mp4")
                        }
                    assertEquals("audio/mp4", row.mime)
                    val read = db.media.openMedia(row.id) as MediaReadResult.Ready
                    assertEquals(sample.length(), read.byteCount)
                    assertTrue(read.stream.use { it.readNBytes(16) }.contentEquals(bytes))
                    Log.i("KladdeSyntheticRecorder", "MediaRecorder ftyp major=$brand; imported audio/mp4; verified encrypted-vault read")
                }
            } finally {
                sample.delete()
            }
            Unit
        }

    internal class Fixture : Closeable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var opened: VaultSession? = null
        val session get() = checkNotNull(opened)
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")

        suspend fun open(mode: VaultOpenMode): KladdeDatabase {
            check(opened == null)
            val vault = VaultSession(generation, key).also { opened = it }
            return KladdeDatabaseFactory.openForSession(context, vault, mode)
        }

        fun closeSession() {
            opened?.close()
            opened = null
        }

        override fun close() {
            closeSession()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }
}
