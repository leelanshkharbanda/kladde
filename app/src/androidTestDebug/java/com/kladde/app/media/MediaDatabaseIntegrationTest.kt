package com.kladde.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.ProfileEntity
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.UUID
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class MediaDatabaseIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val bytes =
        ByteArrayOutputStream().use { output ->
            val image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.GREEN)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                image.recycle()
            }
            output.toByteArray()
        }

    @Test
    fun attachmentReadsAfterSourceDisappearsAndTheEncryptedDatabaseReopens() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val draft = fixture.draft(db)
                val original = File(context.cacheDir, "k05-${fixture.generation}.png")
                try {
                    original.writeBytes(bytes)
                    val uri = Uri.fromFile(original)
                    val input = checkNotNull(context.contentResolver.openInputStream(uri))
                    val first = db.media.importImage(draft, input, 1, 1, "image/png")
                    val reader = (db.media.openMedia(first.id) as MediaReadResult.Ready).stream
                    assertTrue(original.delete())
                    assertTrue(runCatching { context.contentResolver.openInputStream(uri) }.isFailure)
                    assertEquals(2, db.media.rotateKey())
                    val second = db.media.importImage(draft, bytes.inputStream(), 1, 1)
                    assertEquals(1, first.keyVersion)
                    assertEquals(2, second.keyVersion)
                    fixture.closeSession()
                    assertTrue(runCatching { reader.read() }.exceptionOrNull() is IOException)
                    val reopened = fixture.open(VaultOpenMode.EXISTING)
                    assertEquals(listOf(first.id, second.id), reopened.draftDao().getDraftMedia(draft.id).map { it.mediaId })
                    assertArrayEquals(bytes, reopened.media.readBytes(first.id))
                    assertArrayEquals(bytes, reopened.media.readBytes(second.id))
                    assertFalse(File(fixture.mediaDir, first.id).readBytes().contentEquals(bytes))
                } finally {
                    original.delete()
                }
            }
        }

    @Test
    fun publishInterruptionsAndRollbackConvergeAfterReopen() =
        runBlocking {
            for (step in PublishStep.entries) {
                Fixture().use { fixture ->
                    val db = fixture.open(VaultOpenMode.CREATE)
                    val draft = fixture.draft(db)
                    val kept = db.media.importImage(draft, bytes.inputStream(), 1, 1)
                    db.media.onPublishStep = { if (it == step) throw IOException("synthetic interruption") }
                    assertTrue(
                        runCatching { db.media.importImage(draft, bytes.inputStream(), 1, 1) }
                            .exceptionOrNull() is IOException,
                    )
                    fixture.closeSession()
                    val reopened = fixture.open(VaultOpenMode.EXISTING)
                    val links = reopened.draftDao().getDraftMedia(draft.id)
                    assertEquals(if (step == PublishStep.COMMITTED) 2 else 1, links.size)
                    assertEquals(kept.id, links.first().mediaId)
                    assertEquals(links.map { it.mediaId }.toSet(), fixture.mediaDir.list()!!.toSet())
                    links.forEach { assertArrayEquals(bytes, reopened.media.readBytes(it.mediaId)) }
                    assertEquals(MediaReconciliation(0, emptyList()), reopened.media.reconcile())
                    val next = reopened.media.importImage(draft, bytes.inputStream(), 1, 1)
                    assertEquals(
                        links.size,
                        reopened
                            .draftDao()
                            .getDraftMedia(draft.id)
                            .last()
                            .position,
                    )
                    assertArrayEquals(bytes, reopened.media.readBytes(next.id))
                }
            }
        }

    @Test
    fun sharedAvatarSurvivesLastOwnerRemovalUntilSnapshotReleasesIt() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val person = PersonEntity("person", "ana", "ana", createdMs = 1, updatedMs = 1)
                db.peopleDao().upsertProfile(ProfileEntity(name = "Owner", createdMs = 1, updatedMs = 1))
                db.peopleDao().insertPerson(person)
                val avatar = db.media.importImage(MediaOwner.Profile, bytes.inputStream(), 1, 1)
                db.media.link(MediaOwner.Person(person.id), avatar.id)
                db.media.unlink(MediaOwner.Profile, avatar.id)
                assertEquals(MediaReconciliation(0, emptyList()), db.media.reconcile())
                assertEquals(avatar.id, db.peopleDao().getPersonById(person.id)?.avatarId)
                assertArrayEquals(bytes, db.media.readBytes(avatar.id))
                coroutineScope {
                    val pinned = CompletableDeferred<Unit>()
                    val snapshot =
                        launch {
                            db.media.withPinnedSnapshot(
                                capture = { MediaSnapshot("avatar", setOf(avatar.id)) },
                                consume = {
                                    assertArrayEquals(bytes, db.media.readBytes(avatar.id))
                                    pinned.complete(Unit)
                                    awaitCancellation()
                                },
                            )
                        }
                    try {
                        withTimeout(5_000) { pinned.await() }
                        db.media.unlink(MediaOwner.Person(person.id), avatar.id)
                        assertEquals(MediaReconciliation(0, emptyList()), db.media.reconcile())
                        assertArrayEquals(bytes, db.media.readBytes(avatar.id))
                    } finally {
                        snapshot.cancelAndJoin()
                    }
                    assertTrue(snapshot.isCancelled)
                }
                assertEquals(MediaReconciliation(1, emptyList()), db.media.reconcile())
                assertFalse(File(fixture.mediaDir, avatar.id).exists())
                assertEquals(MediaReadResult.Unavailable(MediaReadResult.Reason.NO_RECORD), db.media.openMedia(avatar.id))
            }
        }

    @Test
    fun missingThumbnailIsRebuildableButMissingOriginalStaysReferencedAndBlocksSnapshot() =
        runBlocking {
            Fixture().use { fixture ->
                var db = fixture.open(VaultOpenMode.CREATE)
                val draft = fixture.draft(db)
                val original = db.media.importImage(draft, bytes.inputStream(), 1, 1)
                val marker = "K05-thumbnail-${fixture.generation}"
                val thumbnail = bytes.withPngMarker(marker)
                db.media.writeThumbnail(original.id, thumbnail.inputStream(), "image/png")
                val thumbs = fixture.mediaDir.list()!!.filter { it != original.id }
                assertEquals(1, thumbs.size)
                val oldThumbnail = File(fixture.mediaDir, thumbs.single())
                assertFalse(oldThumbnail.readBytes().toString(Charsets.ISO_8859_1).contains(marker))
                assertArrayEquals(thumbnail, db.media.readThumbnailBytes(original.id))
                assertTrue(oldThumbnail.delete())
                fixture.closeSession()
                db = fixture.open(VaultOpenMode.EXISTING)
                assertEquals(MediaReconciliation(0, emptyList()), db.media.reconcile())
                assertEquals(MediaReadResult.Unavailable(MediaReadResult.Reason.NO_RECORD), db.media.openThumbnail(original.id))
                assertArrayEquals(bytes, db.media.readBytes(original.id))
                db.media.writeThumbnail(original.id, thumbnail.inputStream(), "image/png")
                assertArrayEquals(thumbnail, db.media.readThumbnailBytes(original.id))
                assertFalse(oldThumbnail.exists())

                assertTrue(File(fixture.mediaDir, original.id).delete())
                fixture.closeSession()
                db = fixture.open(VaultOpenMode.EXISTING)
                assertEquals(listOf(original.id), db.mediaDao().getAllIds())
                assertEquals(MediaReconciliation(0, listOf(original.id)), db.media.reconcile())
                assertNotNull(db.mediaDao().getById(original.id))
                assertEquals(listOf(original.id), db.draftDao().getDraftMedia(draft.id).map { it.mediaId })
                assertEquals(MediaReadResult.Unavailable(MediaReadResult.Reason.MISSING_FILE), db.media.openMedia(original.id))
                val commit =
                    runCatching {
                        db.media.withReadyAttachments(listOf(original.id)) { draftDao().deleteById(draft.id) }
                    }
                assertEquals(MediaReadResult.Reason.MISSING_FILE, (commit.exceptionOrNull() as UnavailableMediaException).reason)
                assertNotNull(db.draftDao().getById(draft.id))
                val backup =
                    runCatching {
                        db.media.withPinnedSnapshot(
                            capture = { MediaSnapshot(Unit, setOf(original.id)) },
                            consume = { error("incomplete snapshot must not be consumed") },
                        )
                    }
                assertTrue(backup.exceptionOrNull() is IOException)
            }
        }

    @Test
    fun incompleteTailCannotEnterACommitThatRequiresReadyAttachments() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val draft = fixture.draft(db)
                val payload =
                    ByteArrayOutputStream().use { output ->
                        val random = Random(601)
                        val pixels = IntArray(128 * 128) { random.nextInt() or 0xff000000.toInt() }
                        val image = Bitmap.createBitmap(pixels, 128, 128, Bitmap.Config.ARGB_8888)
                        try {
                            check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                        } finally {
                            image.recycle()
                        }
                        output.toByteArray()
                    }
                val media = db.media.importImage(draft, payload.inputStream(), 128, 128)
                db.media.withReadyAttachments(listOf(media.id)) {
                    assertEquals(draft.id, draftDao().getById(draft.id)?.id)
                }
                RandomAccessFile(File(fixture.mediaDir, media.id), "rw").use { file -> file.setLength(file.length() - 40) }
                (db.media.openMedia(media.id) as MediaReadResult.Ready).stream.close()
                val result =
                    runCatching {
                        db.media.withReadyAttachments(listOf(media.id)) { draftDao().deleteById(draft.id) }
                    }
                assertEquals(MediaReadResult.Reason.UNREADABLE, (result.exceptionOrNull() as UnavailableMediaException).reason)
                assertEquals(listOf(media.id), db.draftDao().getDraftMedia(draft.id).map { it.mediaId })
            }
        }

    @Test
    fun encryptedSchemaOneMigratesWithoutDroppingTheDraftOrOldReference() =
        runBlocking {
            Fixture().use { fixture ->
                KladdeDatabaseFactory.ensureNativeLoaded()
                val oldKey = fixture.key.copyOf()
                try {
                    val helper =
                        MigrationTestHelper(
                            InstrumentationRegistry.getInstrumentation(),
                            KladdeDatabase::class.java,
                            emptyList(),
                            SupportOpenHelperFactory(oldKey),
                        )
                    val name = KladdeDatabase.fileNameForGeneration(fixture.generation)
                    val oldId = UUID.randomUUID().toString()
                    helper.createDatabase(name, 1).use { old ->
                        old.execSQL(
                            "INSERT INTO draft(id, slot, payload_version, payload, revision, updated_ms) VALUES ('draft', 'new', 1, '{}', 1, 1)",
                        )
                        old.execSQL(
                            "INSERT INTO media(id, kind, mime, byte_count, width_px, height_px, created_ms) VALUES (?, 'image', 'image/png', 1, 1, 1, 1)",
                            arrayOf(oldId),
                        )
                        old.execSQL("INSERT INTO draft_media (draft_id, position, media_id) VALUES ('draft', 0, ?)", arrayOf(oldId))
                    }
                    val db = fixture.open(VaultOpenMode.EXISTING)
                    val old = db.mediaDao().getById(oldId)
                    assertEquals(1, old?.keyVersion)
                    assertEquals("attachment", old?.purpose)
                    assertEquals(MediaReadResult.Unavailable(MediaReadResult.Reason.MISSING_FILE), db.media.openMedia(oldId))
                    val added = db.media.importImage(MediaOwner.Draft("draft"), bytes.inputStream(), 1, 1)
                    assertEquals(listOf(oldId, added.id), db.draftDao().getDraftMedia("draft").map { it.mediaId })
                    assertArrayEquals(bytes, db.media.readBytes(added.id))
                } finally {
                    oldKey.fill(0)
                }
            }
        }

    private suspend fun MediaRepository.readThumbnailBytes(id: String): ByteArray =
        (openThumbnail(id) as MediaReadResult.Ready).stream.use { it.readBytes() }

    private suspend fun MediaRepository.readBytes(id: String): ByteArray =
        (openMedia(id) as MediaReadResult.Ready).stream.use { it.readBytes() }

    private inner class Fixture : Closeable {
        val generation = UUID.randomUUID().toString()
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        var session: VaultSession? = null

        suspend fun open(mode: VaultOpenMode): KladdeDatabase {
            check(session == null)
            val start = VaultSession(generation, key).also { session = it }
            return KladdeDatabaseFactory.openForSession(context, start, mode)
        }

        suspend fun draft(db: KladdeDatabase): MediaOwner.Draft {
            val owner = MediaOwner.Draft(UUID.randomUUID().toString())
            db.draftDao().upsert(DraftEntity(owner.id, "new", payloadVersion = 1, payload = "{}", revision = 1, updatedMs = 1))
            return owner
        }

        fun closeSession() {
            session?.close()
            session = null
        }

        override fun close() {
            closeSession()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }
}
