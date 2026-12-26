package com.kladde.app.backup

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.ReminderEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.RecordCommittedInlineReplies
import com.kladde.app.inbox.RecordCommittedVisits
import com.kladde.app.inbox.VaultCaptureKeys
import com.kladde.app.inbox.VisitSettlement
import com.kladde.app.media.MediaOwner
import com.kladde.app.notes.NoteDraft
import com.kladde.app.reminders.InlineReplyPayload
import com.kladde.app.reminders.InlineReplySample
import com.kladde.app.reminders.VaultInlineReplyStore
import com.kladde.app.settings.LocalSecurityPreferences
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsFormat
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.tags.TagWriteResult
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.visits.VaultVisitStore
import com.kladde.app.visits.VisitCapturePayload
import com.kladde.app.visits.VisitFix
import com.kladde.app.visits.VisitSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.util.Passphrase
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class RoomBackupDeviceTest {
    @Test fun actualRoomCutoffKeepsTagIdentityDisabledRemindersCompletedTranscriptAndOwnedMedia() =
        runBlocking {
            withTimeout(30_000) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val generation = UUID.randomUUID().toString()
                val key = ByteArray(32).also(SecureRandom()::nextBytes)
                val vault = VaultSession(generation, key)
                val output = File.createTempFile("k42-synthetic-", ".pgp", context.noBackupFilesDir)
                try {
                    val database = KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE)
                    val tags = TagsRepository(database)
                    val tag = (tags.add("Original label") as TagWriteResult.Saved).tag
                    assertTrue(tags.rename(tag.id, "Before cutoff") is TagWriteResult.Saved)

                    val entryId = UUID.randomUUID().toString()
                    database.entryDao().insert(
                        EntryEntity(
                            id = entryId,
                            body = "Synthetic entry body",
                            occurredMs = 1_709_226_000_000L,
                            zoneId = "UTC",
                            offsetSec = 0,
                            localDay = "2024-02-29",
                            minute = 17 * 60,
                            createdMs = 1_709_226_000_000L,
                            updatedMs = 1_709_226_000_000L,
                            manualTime = true,
                            manualPlace = true,
                        ),
                    )
                    val audio = database.media.importAudio(MediaOwner.Entry(entryId), syntheticWav().inputStream(), 100L, "audio/wav")
                    database.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = audio.id,
                            state = TranscriptState.COMPLETE.code,
                            locale = "en",
                            engine = "offline",
                            text = "Published transcript marker",
                            attemptId = "secret-attempt",
                            errorCode = "stale-error",
                            updatedMs = 1_709_226_000_000L,
                        ),
                    )
                    val failedAudio =
                        database.media.importAudio(MediaOwner.Entry(entryId), syntheticWav().inputStream(), 100L, "audio/wav")
                    database.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = failedAudio.id,
                            state = TranscriptState.FAILED.code,
                            locale = "en",
                            engine = "offline",
                            text = "UNPUBLISHED-FAILED-TRANSCRIPT",
                            attemptId = "failed-attempt",
                            errorCode = "err-500",
                            updatedMs = 1_709_226_000_000L,
                        ),
                    )

                    val draft =
                        checkNotNull(
                            EntriesRepository(database).begin(
                                DraftSlot.New,
                                EntryMoment.fromInstant(Instant.parse("2024-02-29T17:00:00Z"), ZoneOffset.UTC),
                            ),
                        )
                    val original = syntheticPng()
                    val image =
                        database.media.importImage(
                            MediaOwner.Draft(draft.stamp.id.value),
                            original.inputStream(),
                            2,
                            2,
                            "image/png",
                        )
                    database.media.writeThumbnail(image.id, original.inputStream(), "image/png")
                    val derivativeId = checkNotNull(database.mediaStorageDao().thumbnail(image.id)).objectId
                    val orphan =
                        database.media.importImage(
                            MediaOwner.Draft(draft.stamp.id.value),
                            original.inputStream(),
                            2,
                            2,
                            "image/png",
                        )
                    database.media.unlink(MediaOwner.Draft(draft.stamp.id.value), orphan.id)

                    val person =
                        PersonEntity(
                            id = UUID.randomUUID().toString(),
                            handle = "ana",
                            handleKey = "ana",
                            displayName = "Ana",
                            createdMs = 1_709_226_000_000L,
                            updatedMs = 1_709_226_000_000L,
                        )
                    database.peopleDao().insertPerson(person)
                    val noteDraft =
                        NoteDraft(
                            id = UUID.randomUUID().toString(),
                            personId = person.id,
                            targetId = null,
                            categoryId = null,
                            baseUpdatedMs = null,
                            body = "Synthetic private note draft",
                            anchor = 0,
                            focus = 4,
                            revision = 1L,
                        )
                    database.noteQueries().insertDraft(noteDraft)
                    database.daySourceDao().upsertReminder(
                        ReminderEntity(
                            id = UUID.randomUUID().toString(),
                            minute = 9 * 60,
                            weekdays = 0x7F,
                            enabled = 1,
                            revision = 2,
                            createdMs = 1_709_226_000_000L,
                            updatedMs = 1_709_226_000_000L,
                        ),
                    )
                    database.preferenceDao().put(
                        VaultPreferenceEntity(
                            SettingsRepository.KEY_PORTABLE_PREFS,
                            SettingsFormat.encode(PortablePreferences(language = "de")),
                        ),
                    )
                    database.preferenceDao().put(
                        VaultPreferenceEntity(
                            SettingsRepository.KEY_SECURITY_PREFS,
                            SettingsFormat.encode(LocalSecurityPreferences(lastVerifiedBackupMs = 99L)),
                        ),
                    )
                    database.preferenceDao().put(
                        VaultPreferenceEntity(VaultCaptureKeys.KEY, "should-never-enter-backup"),
                    )

                    var released = false
                    val fixtureCaptures =
                        object : BackupCaptureBoundary {
                            override val pendingCount = MutableStateFlow<Int?>(0)

                            override suspend fun beginReadySnapshot() = Closeable { released = true }

                            override suspend fun resolvePending() = Unit
                        }
                    val reader = RoomBackupSnapshot(database, vault, fixtureCaptures) { 1_800_000_000_000L }
                    val editDuringMedia =
                        BackupSnapshotReader { records, media ->
                            reader.withSnapshot(records) { pinned ->
                                assertTrue(released)
                                assertTrue(tags.rename(tag.id, "After cutoff") is TagWriteResult.Saved)
                                media(pinned)
                            }
                        }
                    val document =
                        object : NewBackupDocument {
                            override fun openNewOutput(): OutputStream = output.outputStream()

                            override fun reopenInput(): InputStream = output.inputStream()
                        }
                    val text = "fictional Android backup passphrase"
                    var savedAt: Long? = null
                    val result =
                        VerifyBackup(editDuringMedia, { vault.isOpen }) { savedAt = it }
                            .write(document, text.toCharArray()) {}
                    assertEquals(BackupOutcome.Verified(1_800_000_000_000L), result)
                    assertEquals(1_800_000_000_000L, savedAt)
                    assertEquals("After cutoff", database.tagDao().getTagById(tag.id)?.name)

                    val decoded = readArchive(output, text)
                    val tagJsonl = decoded.members.getValue(BackupCollection.Tag.member)
                    assertTrue(tagJsonl.contains(tag.id))
                    assertTrue(tagJsonl.contains("Before cutoff") && !tagJsonl.contains("After cutoff"))
                    val entryJsonl = decoded.members.getValue(BackupCollection.Entry.member)
                    assertTrue(entryJsonl.contains("\"manual_time\":1") && entryJsonl.contains("\"manual_place\":1"))
                    assertTrue(decoded.members.getValue(BackupCollection.Draft.member).contains(draft.stamp.id.value))
                    assertTrue(decoded.members.getValue(BackupCollection.PersonNoteDraft.member).contains("Synthetic private note draft"))
                    val reminderJsonl = decoded.members.getValue(BackupCollection.Reminder.member)
                    assertTrue(reminderJsonl.contains("\"enabled\":0") && !reminderJsonl.contains("\"enabled\":1"))
                    val transcriptJsonl = decoded.members.getValue(BackupCollection.Transcript.member)
                    assertTrue(transcriptJsonl.contains("Published transcript marker"))
                    assertFalse(transcriptJsonl.contains("UNPUBLISHED-FAILED-TRANSCRIPT"))
                    assertTrue(transcriptJsonl.contains("\"attempt_id\":null") && transcriptJsonl.contains("\"error_code\":null"))
                    assertFalse(transcriptJsonl.contains("secret-attempt") || transcriptJsonl.contains("stale-error"))
                    val mediaJsonl = decoded.members.getValue(BackupCollection.Media.member)
                    assertFalse(mediaJsonl.contains(orphan.id) || mediaJsonl.contains("purpose") || mediaJsonl.contains("key_version"))
                    val prefsJsonl = decoded.members.getValue(BackupCollection.Preferences.member)
                    assertTrue(prefsJsonl.contains("\"language\":\"de\""))
                    assertFalse(prefsJsonl.contains("lastVerifiedBackupMs") || prefsJsonl.contains("should-never-enter-backup"))
                    assertTrue(decoded.media.getValue("media/${image.id}").contentEquals(original))
                    assertFalse(decoded.media.containsKey("media/${orphan.id}"))
                    assertFalse(mediaJsonl.contains(derivativeId))
                    assertFalse(decoded.media.containsKey("media/$derivativeId"))
                } finally {
                    vault.close()
                    key.fill(0)
                    output.delete()
                    context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                    File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                }
            }
        }

    @Test fun dualProducerRealCaptureInboxCutoffDrainAndPostCutoffExclusion() =
        runBlocking {
            withTimeout(30_000) {
                val app = ApplicationProvider.getApplicationContext<Context>()
                val metaFile = File(app.noBackupFilesDir, "vault/metadata.json")
                val savedMeta = metaFile.takeIf(File::exists)?.readBytes()
                val generation = UUID.randomUUID().toString()
                val key = ByteArray(32).also(SecureRandom()::nextBytes)
                val vault = VaultSession(generation, key)
                val output = File.createTempFile("k42-dual-inbox-", ".pgp", app.noBackupFilesDir)
                try {
                    metaFile.parentFile?.mkdirs()
                    val syntheticWrap =
                        WrappedSecret(
                            ciphertextBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)),
                            ivBase64 = Base64.getEncoder().encodeToString(byteArrayOf(5, 6, 7, 8)),
                        )
                    FileVaultMetadataStore(metaFile).writeAtomic(
                        WrappedVaultMetadata(generation, syntheticWrap, setupComplete = true),
                    )
                    val database = KladdeDatabaseFactory.openForSession(app, vault, VaultOpenMode.CREATE)
                    val allowDrain = AtomicBoolean(false)
                    val realVisits = VaultVisitStore(database, vault)
                    val realInline = VaultInlineReplyStore(database, vault)
                    val gatedVisits =
                        RecordCommittedVisits { samples, known, now ->
                            if (!allowDrain.get()) {
                                VisitSettlement(emptySet()) {}
                            } else {
                                realVisits.plan(samples, known, now)
                            }
                        }
                    val gatedInline =
                        RecordCommittedInlineReplies { replies, known, now ->
                            if (!allowDrain.get()) {
                                emptySet()
                            } else {
                                realInline.persist(replies, known, now)
                            }
                        }
                    val boundary =
                        AndroidBackupCaptureBoundary(
                            context = app,
                            database = database,
                            vault = vault,
                            visits = { gatedVisits },
                            inlineReplies = { gatedInline },
                        )

                    val visitGrant = checkNotNull(AndroidCaptureInboxHost.enableVisits(app, database, vault, gatedVisits))
                    val inlineGrant =
                        checkNotNull(
                            AndroidCaptureInboxHost.enableInlineReplies(app, database, vault, gatedVisits, gatedInline),
                        )

                    val t0 = Instant.now().minusSeconds(7_200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                    val fix = checkNotNull(VisitFix.coarse(52.52, 13.405, 40f))
                    val visitBytes1 = VisitCapturePayload.encode(VisitSample(UUID.randomUUID(), t0, ZoneId.of("UTC"), fix))
                    val visitBytes2 =
                        VisitCapturePayload.encode(
                            VisitSample(UUID.randomUUID(), t0.plusSeconds(600), ZoneId.of("UTC"), fix),
                        )
                    val inlineBytes =
                        checkNotNull(
                            InlineReplyPayload.encode(InlineReplySample(UUID.randomUUID(), "K42-DRAINED-INLINE-REPLY", t0, ZoneOffset.UTC)),
                        )
                    assertEquals(
                        CaptureAdmission.Queued,
                        AndroidCaptureInboxHost.enqueue(app, visitGrant, UUID.randomUUID(), visitBytes1),
                    )
                    assertEquals(
                        CaptureAdmission.Queued,
                        AndroidCaptureInboxHost.enqueue(app, visitGrant, UUID.randomUUID(), visitBytes2),
                    )
                    assertEquals(
                        CaptureAdmission.Queued,
                        AndroidCaptureInboxHost.enqueue(app, inlineGrant, UUID.randomUUID(), inlineBytes),
                    )

                    // While gated closed, all 3 captures stay pending and backup fails closed.
                    assertEquals(3, boundary.refresh())
                    assertNull(boundary.beginReadySnapshot())
                    val blockedOut =
                        VerifyBackup(RoomBackupSnapshot(database, vault, boundary), { vault.isOpen }) {}
                            .write(
                                object : NewBackupDocument {
                                    override fun openNewOutput(): OutputStream = output.outputStream()

                                    override fun reopenInput(): InputStream = output.inputStream()
                                },
                                "fictional dual producer passphrase".toCharArray(),
                            ) {}
                    assertTrue(blockedOut is BackupOutcome.Failed)

                    // Open drain gate and resolve both producers through the real shared inbox.
                    allowDrain.set(true)
                    boundary.resolvePending()
                    assertEquals(0, boundary.pendingCount.value)

                    // Queue a post-cutoff inline reply right after the snapshot anchor releases.
                    val postCutoffOp = UUID.randomUUID()
                    val postCutoffBytes =
                        checkNotNull(
                            InlineReplyPayload.encode(
                                InlineReplySample(postCutoffOp, "K42-POST-CUTOFF-NEXT-BACKUP", t0.plusSeconds(1200), ZoneOffset.UTC),
                            ),
                        )
                    var postCutoffQueued = false
                    val reader = RoomBackupSnapshot(database, vault, boundary) { 1_800_000_000_123L }
                    val enqueueAfterCutoff =
                        BackupSnapshotReader { records, media ->
                            reader.withSnapshot(records) { pinned ->
                                postCutoffQueued = AndroidCaptureInboxHost.enqueue(app, inlineGrant, postCutoffOp, postCutoffBytes) ==
                                    CaptureAdmission.Queued
                                media(pinned)
                            }
                        }
                    val verified =
                        VerifyBackup(enqueueAfterCutoff, { vault.isOpen }) {}
                            .write(
                                object : NewBackupDocument {
                                    override fun openNewOutput(): OutputStream = output.outputStream()

                                    override fun reopenInput(): InputStream = output.inputStream()
                                },
                                "fictional dual producer passphrase".toCharArray(),
                            ) {}
                    assertEquals(BackupOutcome.Verified(1_800_000_000_123L), verified)
                    assertTrue(postCutoffQueued)

                    val decoded = readArchive(output, "fictional dual producer passphrase")
                    val entries = decoded.members.getValue(BackupCollection.Entry.member)
                    val visits = decoded.members.getValue(BackupCollection.Visit.member)
                    assertTrue(entries.contains("K42-DRAINED-INLINE-REPLY"))
                    assertFalse(entries.contains("K42-POST-CUTOFF-NEXT-BACKUP"))
                    assertTrue(visits.contains("525200000"))
                    assertFalse(decoded.members.keys.any { it.contains("capture_receipt") })
                    assertFalse(decoded.members.getValue(BackupCollection.Preferences.member).contains(VaultCaptureKeys.KEY))
                } finally {
                    vault.close()
                    key.fill(0)
                    output.delete()
                    app.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                    File(app.noBackupFilesDir, "media/$generation").deleteRecursively()
                    File(app.noBackupFilesDir, "sealed_captures")
                        .listFiles()
                        ?.filter { it.name.startsWith(generation) }
                        ?.forEach(File::delete)
                    if (savedMeta != null) {
                        val atomic = AtomicFile(metaFile)
                        val s = atomic.startWrite()
                        s.write(savedMeta)
                        atomic.finishWrite(s)
                    } else {
                        metaFile.delete()
                        File(metaFile.path + ".bak").delete()
                        File(metaFile.path + ".new").delete()
                    }
                }
            }
        }

    @Test fun safDocumentProviderChecksEmptyDeclineRevokeAfterWriteAndDelete() =
        runBlocking {
            val context = SyntheticBackupDocumentsProvider.wrappedContext(ApplicationProvider.getApplicationContext())
            SyntheticBackupDocumentsProvider.clearState()
            val existingId = "existing-nonempty.pgp"
            val revokeId = "revoke-after-write.pgp"
            val deleteId = "incomplete-delete.pgp"
            try {
                SyntheticBackupDocumentsProvider.fileFor(context, existingId).writeBytes(byteArrayOf(42, 43))
                val existingDoc =
                    checkNotNull(
                        AndroidBackupDocument.fromCreatedDocument(context, SyntheticBackupDocumentsProvider.uriFor(existingId)),
                    )
                val declineResult =
                    VerifyBackup(
                        BackupSnapshotReader { _, _ -> error("must not read snapshot") },
                        { true },
                    ) {}.write(existingDoc, "fictional saf passphrase".toCharArray()) {}
                assertEquals(BackupOutcome.Failed(mayContainIncompleteOutput = false), declineResult)
                assertFalse(existingDoc.removeIncomplete())
                assertFalse(SyntheticBackupDocumentsProvider.wasDeleted(existingId))

                SyntheticBackupDocumentsProvider.fileFor(context, revokeId).writeBytes(ByteArray(0))
                val revokeDoc =
                    checkNotNull(
                        AndroidBackupDocument.fromCreatedDocument(context, SyntheticBackupDocumentsProvider.uriFor(revokeId)),
                    )
                assertNotNull(revokeDoc.displayName())
                val emptySnapshot =
                    BackupSnapshotReader { records, media ->
                        records(
                            object : BackupRecordSnapshot {
                                override val schemaVersion = 4
                                override val utcMillis = 1_800_000_000_000L

                                override suspend fun records(
                                    collection: BackupCollection,
                                    emit: suspend (kotlinx.serialization.json.JsonObject) -> Unit,
                                ) = Unit
                            },
                        )
                        media(
                            object : BackupMediaSnapshot {
                                override val originals = emptyList<BackupOriginal>()

                                override suspend fun openOriginal(id: String): InputStream = error("none")
                            },
                        )
                    }
                var savedAt = 77L
                val revokedOutcome =
                    VerifyBackup(emptySnapshot, { true }) { savedAt = it }
                        .write(revokeDoc, "fictional saf passphrase".toCharArray()) { stage ->
                            if (stage is BackupProgress.Verifying) SyntheticBackupDocumentsProvider.revokeRead(revokeId)
                        }
                assertEquals(BackupOutcome.Failed(mayContainIncompleteOutput = true), revokedOutcome)
                assertEquals(77L, savedAt)
                assertTrue(revokeDoc.removeIncomplete())
                assertTrue(SyntheticBackupDocumentsProvider.wasDeleted(revokeId))

                SyntheticBackupDocumentsProvider.fileFor(context, deleteId).writeBytes(ByteArray(0))
                val deleteDoc =
                    checkNotNull(
                        AndroidBackupDocument.fromCreatedDocument(context, SyntheticBackupDocumentsProvider.uriFor(deleteId)),
                    )
                deleteDoc.openNewOutput().use { it.write(byteArrayOf(1, 2, 3)) }
                assertTrue(deleteDoc.removeIncomplete())
                assertTrue(SyntheticBackupDocumentsProvider.wasDeleted(deleteId))
            } finally {
                SyntheticBackupDocumentsProvider.clearState()
                listOf(existingId, revokeId, deleteId).forEach {
                    SyntheticBackupDocumentsProvider.fileFor(context, it).delete()
                }
            }
        }

    @Test fun missingOriginalAndPendingCapturesFailClosedAndReleaseCutoff() =
        runBlocking {
            withTimeout(20_000) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val generation = UUID.randomUUID().toString()
                val key = ByteArray(32).also(SecureRandom()::nextBytes)
                val vault = VaultSession(generation, key)
                val output = File.createTempFile("k42-missing-", ".pgp", context.noBackupFilesDir)
                try {
                    val database = KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE)
                    val draft =
                        checkNotNull(
                            EntriesRepository(database).begin(
                                DraftSlot.New,
                                EntryMoment.fromInstant(Instant.parse("2024-02-29T17:00:00Z"), ZoneOffset.UTC),
                            ),
                        )
                    val image =
                        database.media.importImage(
                            MediaOwner.Draft(draft.stamp.id.value),
                            syntheticPng().inputStream(),
                            2,
                            2,
                            "image/png",
                        )

                    val blockedBoundary =
                        object : BackupCaptureBoundary {
                            override val pendingCount = MutableStateFlow<Int?>(1)

                            override suspend fun beginReadySnapshot(): Closeable? = null

                            override suspend fun resolvePending() = Unit
                        }
                    val blockedReader = RoomBackupSnapshot(database, vault, blockedBoundary)
                    var date = 11L
                    val document =
                        object : NewBackupDocument {
                            override fun openNewOutput(): OutputStream = output.outputStream()

                            override fun reopenInput(): InputStream = output.inputStream()
                        }
                    assertTrue(
                        VerifyBackup(blockedReader, { vault.isOpen }) { date = it }
                            .write(document, "fictional backup passphrase".toCharArray()) {} is BackupOutcome.Failed,
                    )
                    assertEquals(11L, date)

                    assertTrue(File(context.noBackupFilesDir, "media/$generation/${image.id}").delete())
                    var released = false
                    val readyBoundary =
                        object : BackupCaptureBoundary {
                            override val pendingCount = MutableStateFlow<Int?>(0)

                            override suspend fun beginReadySnapshot() = Closeable { released = true }

                            override suspend fun resolvePending() = Unit
                        }
                    val missingResult =
                        runCatching {
                            RoomBackupSnapshot(database, vault, readyBoundary).withSnapshot({}, { error("must not stream") })
                        }
                    assertTrue(missingResult.exceptionOrNull() is IOException)
                    assertTrue(released)
                } finally {
                    vault.close()
                    key.fill(0)
                    output.delete()
                    context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                    File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                }
            }
        }

    private data class DecodedArchive(
        val members: Map<String, String>,
        val media: Map<String, ByteArray>,
    )

    private fun readArchive(
        file: File,
        password: String,
    ): DecodedArchive {
        val members = linkedMapOf<String, String>()
        val media = linkedMapOf<String, ByteArray>()
        val api = PGPainless.getInstance()
        val passphrase = Passphrase.fromPassword(password)
        try {
            file.inputStream().use { artifact ->
                api
                    .processMessage()
                    .onInputStream(artifact)
                    .withOptions(ConsumerOptions.get(api).addMessagePassphrase(passphrase))
                    .use { decrypted ->
                        val zip = ZipInputStream(decrypted)
                        while (true) {
                            val item = zip.nextEntry ?: break
                            if (item.name.startsWith("media/")) {
                                media[item.name] = zip.readBytes()
                            } else {
                                members[item.name] = zip.readBytes().decodeToString()
                            }
                        }
                        decrypted.transferTo(OutputStream.nullOutputStream())
                        zip.close()
                    }
            }
        } finally {
            passphrase.clear()
        }
        return DecodedArchive(members, media)
    }

    private fun syntheticPng(): ByteArray {
        val pixels = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { pixels.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            pixels.recycle()
        }
    }

    private fun syntheticWav(): ByteArray {
        val dataBytes = 32
        val buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".encodeToByteArray())
        buffer.putInt(36 + dataBytes)
        buffer.put("WAVE".encodeToByteArray())
        buffer.put("fmt ".encodeToByteArray())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(16_000)
        buffer.putInt(32_000)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".encodeToByteArray())
        buffer.putInt(dataBytes)
        return buffer.array()
    }
}
