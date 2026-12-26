package com.kladde.app.restore

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.ReminderEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.feed.FeedRepository
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RoomRestoreStage
import com.kladde.app.importer.ValidateRestore
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.privacy.K47RestoreOracle
import com.kladde.app.privacy.seedK47RestoreFixture
import com.kladde.app.privacy.verifyK47ReopenedFixture
import com.kladde.app.reminders.InlineReplyPayload
import com.kladde.app.reminders.InlineReplySample
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.reminders.VaultInlineReplyStore
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.HexFormat
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class K44PortableReplacementTest {
    @Test fun firstInstallAndRepeatPreservePortableIdsAndRejectStaleCapture(): Unit =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("k44PortableReplacementOptIn") == "true")
            val app = ApplicationProvider.getApplicationContext<Context>()
            check(
                Build.VERSION.SDK_INT == 37 && Build.PRODUCT.startsWith("sdk_") &&
                    app.packageName == "com.kladde.app.debug" &&
                    (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            )
            mark("fixture_setup", "start", 0)
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k44-portable-").toFile()
            val target = Scratch(app, File(root, "target"))
            val archive = File(root, "verified-portable.pgp")
            val expected = FixtureContent()
            try {
                withTimeout(95_000) {
                    phase("write_archive") {
                        writeVerifiedArchive(Scratch(app, File(root, "source")), archive, expected::seed)
                    }
                    FixtureKeys().use { keys ->
                        val restore = TargetRestore(target, archive, keys)
                        try {
                            assertEquals(VaultState.New, restore.controller.initialize())
                            assertNull(restore.selection.selected())
                            assertEquals(
                                ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                                phase("first_install") { restore.install(AuthResult.Success) },
                            )
                            val first = checkNotNull(restore.selection.selected()).generationId
                            val old = phase("first_reopen") { restore.freshOpen() }
                            assertEquals(first, old.first.generationId)
                            phase("first_read") { expected.assertPortable(old) }
                            assertTrue(restore.retired.isEmpty())

                            phase("dismiss_review") { restore.dismissReview() }
                            assertEquals(first, restore.selection.selected()?.generationId)
                            assertTrue(File(target.noBackupFilesDir, "restore-staging-v1").list().orEmpty().isEmpty())
                            assertEquals(
                                ReplacementResult.NOT_APPLIED,
                                phase("cancel_auth") { restore.install(AuthResult.Cancelled) },
                            )
                            assertEquals(
                                ReplacementResult.NOT_APPLIED,
                                phase("failed_auth") { restore.install(AuthResult.Failed) },
                            )
                            assertEquals(first, restore.selection.selected()?.generationId)
                            assertTrue(old.first.isOpen)
                            assertNull(restore.selection.plan())

                            val (vault, db) = old
                            val captured =
                                phase("enable_fixture_capture") {
                                    checkNotNull(
                                        AndroidCaptureInboxHost.enableInlineReplies(
                                            target,
                                            db,
                                            vault,
                                            inlineReplies = VaultInlineReplyStore(db, vault),
                                        ),
                                    )
                                }
                            assertTrue(AndroidCaptureInboxHost.isAdmitted(target, captured))
                            restore.rejectReviewAfterRealCapture(captured, db)
                            assertEquals(first, restore.selection.selected()?.generationId)
                            assertTrue(vault.isOpen)
                            assertNull(restore.selection.plan())
                            assertEquals(expected.entry, db.entryDao().getById(expected.entry.id))
                            assertEquals(1, db.entryDao().getAll().count { it.body == CAPTURE })
                            val staleCandidate = restore.discarded.single()
                            assertNotEquals(first, staleCandidate)
                            assertFalse(target.generationDatabase(staleCandidate).exists())
                            assertTrue(restore.retired.isEmpty())

                            assertEquals(
                                ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                                phase("second_install") { restore.install(AuthResult.Success) },
                            )
                            val second = checkNotNull(restore.selection.selected()).generationId
                            assertNotEquals(first, second)
                            assertNotEquals(staleCandidate, second)
                            assertFalse(vault.isOpen)
                            assertEquals(listOf(staleCandidate), restore.discarded)
                            assertTrue(restore.retired.isEmpty())
                            assertTrue(target.generationDatabase(first).isFile)
                            val reopened = phase("second_reopen") { restore.freshOpen() }
                            assertEquals(second, reopened.first.generationId)
                            phase("second_read") { expected.assertPortable(reopened) }
                            assertFalse(AndroidCaptureInboxHost.isAdmitted(target, captured))
                            assertEquals(listOf(first), restore.retired)
                            assertEquals(listOf(staleCandidate), restore.discarded)
                            assertFalse(target.generationDatabase(first).exists())
                            assertTrue(target.generationDatabase(second).isFile)
                            assertEquals(listOf(first, second), restore.reconciled)
                            assertEquals(
                                GenerationRecovery.NO_PENDING_SWITCH,
                                restore.operation().afterFreshColdUnlock { GenerationReadability.NOT_CHECKED },
                            )
                            assertEquals(listOf(first), restore.retired)
                            assertEquals(listOf(staleCandidate), restore.discarded)
                            assertTrue(File(target.noBackupFilesDir, "restore-staging-v1").list().orEmpty().isEmpty())
                            InstrumentationRegistry.getInstrumentation().sendStatus(
                                2,
                                Bundle().apply {
                                    putString(
                                        "stream",
                                        "\nK44_PORTABLE fresh=1 replacements=1 exactIds=true " +
                                            "reviewDismissed=true authDeniedUnchanged=true staleCapturePreserved=true " +
                                            "grants=0 activeReminders=0 " +
                                            "validatedReopens=2 staleCandidateDiscarded=1 previousRetired=1\n",
                                    )
                                },
                            )
                        } finally {
                            observed("close_fixture_session") { restore.active?.first?.close() }
                        }
                    }
                }
            } finally {
                observed("clean_fixture") { root.deleteRecursively() }
            }
        }

    @Test fun firstAndRepeatedRestoreReopenTheCompleteSyntheticQaJournal(): Unit =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("k47PortableDataOnly") == "disposable")
            val app = ApplicationProvider.getApplicationContext<Context>()
            check(
                Build.VERSION.SDK_INT == 37 && Build.HARDWARE == "ranchu" && Build.PRODUCT.startsWith("sdk_") &&
                    app.packageName == "com.kladde.app.debug" &&
                    (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            )
            val actual = File(app.noBackupFilesDir, "vault/metadata.json")
            check(!actual.exists() && !File(actual.path + ".created").exists())
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k47-portable-af-").toFile()
            val target = Scratch(app, File(root, "target"))
            val archive = File(root, "verified-portable.pgp")
            try {
                withTimeout(95_000) {
                    val ids =
                        phase("k47_seed_and_write") {
                            writeVerifiedArchive(Scratch(app, File(root, "source")), archive, ::seedK47RestoreFixture)
                        }
                    FixtureKeys().use { keys ->
                        val restore = TargetRestore(target, archive, keys, expectedEntryCount = 5)
                        try {
                            assertEquals(VaultState.New, restore.controller.initialize())
                            assertNull(restore.selection.selected())
                            val reopens = mutableListOf<String>()
                            repeat(2) { attempt ->
                                val previous = restore.active?.first
                                assertEquals(
                                    ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                                    phase("k47_install_${attempt + 1}") { restore.install(AuthResult.Success) },
                                )
                                assertFalse(previous?.isOpen == true)
                                val selected = checkNotNull(restore.selection.selected()).generationId
                                val (session, database) = phase("k47_reopen_${attempt + 1}") { restore.freshOpen() }
                                assertEquals(selected, session.generationId)
                                reopens +=
                                    phase("k47_independent_read_${attempt + 1}") {
                                        verifyK47ReopenedFixture(session, database, ids)
                                    }
                            }
                            K47RestoreOracle.requireDistinctReopens(reopens[0], reopens[1])
                            assertEquals(reopens, restore.reconciled)
                            assertEquals(listOf(reopens.first()), restore.retired)
                            assertTrue(restore.discarded.isEmpty())
                        } finally {
                            restore.active?.first?.close()
                        }
                    }
                }
            } finally {
                check(root.deleteRecursively())
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK47_AF_PORTABLE reopens=2 posts=5 drafts=1 relationships=exact " +
                            "ownedDigests=4 sourceSwitches=0 activeReminders=0 scope=synthetic-service\n",
                    )
                },
            )
        }

    private class TargetRestore(
        private val target: Scratch,
        private val archive: File,
        private val fixtureKeys: KeyWrapper,
        private val expectedEntryCount: Int = 1,
    ) {
        private val metadata = FileVaultMetadataStore(File(target.vaultDirectory, "metadata.json"))
        val selection = FileGenerationSelection(target.vaultDirectory, metadata)
        var active: Pair<VaultSession, KladdeDatabase>? = null
        private val verified = mutableListOf<Int>()
        val reconciled = mutableListOf<String>()
        val retired = mutableListOf<String>()
        val discarded = mutableListOf<String>()
        var controller: VaultController = newController()
            private set

        private val admission =
            object : ReplacementAdmission {
                override suspend fun readyCutoff(previous: WrappedVaultMetadata?): ReplacementCutoff? {
                    if (previous == null) return ReplacementCutoff(null, 0)
                    val (session, db) = active?.takeIf { it.first.generationId == previous.generationId } ?: return null
                    val epoch = AndroidCaptureInboxHost.prepareReplacement(target, db, session) ?: return null
                    return ReplacementCutoff(previous.generationId, epoch)
                }

                override suspend fun withExact(
                    cutoff: ReplacementCutoff,
                    publish: suspend () -> ReplacementResult,
                ) = AndroidCaptureInboxHost.publishReplacement(target, cutoff.generationId, cutoff.captureRevision, publish)
            }

        fun operation(): RestoreReplacement =
            RestoreReplacement(
                target,
                selection,
                fixtureKeys,
                admission,
                publishPrepared = { previous, cutoff, publish ->
                    controller.whileQuiescedForReplacement(previous, publish) { commit ->
                        admission.withExact(cutoff, commit)
                    }
                },
                reconcileSelected = { reconciled.add(it.generationId) },
                retire = { unselected ->
                    val plan = checkNotNull(selection.plan())
                    val selected = checkNotNull(selection.selected())
                    assertNotEquals(selected.generationId, unselected.generationId)
                    val database = target.generationDatabase(unselected.generationId)
                    when (unselected) {
                        plan.candidate -> {
                            assertEquals(plan.previous, selected)
                            discarded += unselected.generationId
                        }

                        plan.previous -> {
                            assertEquals(plan.candidate, selected)
                            assertEquals(selected.generationId, reconciled.last())
                            assertTrue(database.isFile)
                            retired += unselected.generationId
                        }

                        else -> {
                            error("Unexpected cleanup outside the exact replacement plan")
                        }
                    }
                    observed(if (unselected == plan.candidate) "unlink_discarded_candidate" else "unlink_retired_previous") {
                        if (database.exists()) check(SQLiteDatabase.deleteDatabase(database))
                        check(!database.exists())
                        val originals = File(target.noBackupFilesDir, "media/${unselected.generationId}")
                        check(!originals.exists() || originals.deleteRecursively())
                    }
                },
            )

        private fun newController(): VaultController =
            VaultController(
                metadata,
                fixtureKeys,
                { DeviceCredentialStatus.AVAILABLE },
                openGeneration = { session, mode ->
                    assertEquals(VaultOpenMode.EXISTING, mode)
                    active = session to KladdeDatabaseFactory.openForSession(target, session, mode)
                },
                afterAuthenticatedExistingSelection = {
                    val result =
                        phase("verify_selected_and_reconcile") {
                            operation().afterFreshColdUnlock(onVerified = { verified.add(it.entries) }) {
                                GenerationReadability.NOT_CHECKED
                            }
                        }
                    result == GenerationRecovery.RESTORED
                },
            )

        suspend fun freshOpen(): Pair<VaultSession, KladdeDatabase> {
            assertTrue(restoreBlocksReminders(target))
            assertNull(active?.takeIf { it.first.isOpen })
            controller = newController()
            assertEquals(VaultState.Locked(checkNotNull(selection.selected()).generationId), controller.initialize())
            assertTrue(controller.unlock { AuthResult.Cancelled } is VaultState.Locked)
            assertTrue(restoreBlocksReminders(target))
            assertTrue(controller.unlock { AuthResult.Success } is VaultState.Open)
            assertNull(selection.plan())
            assertFalse(restoreBlocksReminders(target))
            assertEquals(List(reconciled.size) { expectedEntryCount }, verified)
            return checkNotNull(active)
        }

        private suspend fun preview() =
            ValidateRestore(
                { RoomRestoreStage.open(target) },
                3..KladdeDatabase.CURRENT_VERSION,
            ).read(archive::inputStream, PHRASE.toCharArray()) as RestoreOutcome.Preview

        suspend fun dismissReview() {
            preview().use { checkNotNull(operation().review(it)) }
        }

        suspend fun install(auth: AuthResult): ReplacementResult =
            phase("install_validate_archive") { preview() }.use {
                val restore = operation()
                val review = phase("install_review_stamp") { checkNotNull(restore.review(it)) }
                phase("install_publish") { restore.install(review, { true }) { auth } }
            }

        suspend fun rejectReviewAfterRealCapture(
            grant: CaptureGrant,
            db: KladdeDatabase,
        ) = phase("stale_preview") { preview() }.use {
            val restore = operation()
            val review = phase("stale_review_stamp") { checkNotNull(restore.review(it)) }
            val captureId = UUID.randomUUID()
            val input =
                checkNotNull(
                    InlineReplyPayload.encode(
                        InlineReplySample(captureId, CAPTURE, Instant.now(), ZoneOffset.UTC),
                    ),
                )
            try {
                phase("enqueue_fixture_capture") {
                    assertEquals(CaptureAdmission.Queued, AndroidCaptureInboxHost.enqueue(target, grant, captureId, input))
                }
            } finally {
                input.fill(0)
            }
            val session = checkNotNull(AndroidCaptureInboxHost.sessionFor(checkNotNull(active).first))
            phase("settle_fixture_capture") {
                withTimeout(8_000) {
                    while (db.entryDao().getAll().none { entry -> entry.body == CAPTURE } ||
                        session.pendingCount.value != 0
                    ) {
                        session.resolvePending()
                        delay(20)
                    }
                }
            }
            phase("reject_stale_publication") {
                assertEquals(ReplacementResult.NOT_APPLIED, restore.install(review, { true }) { AuthResult.Success })
            }
        }
    }

    private class FixtureContent {
        val entry =
            EntryEntity(
                id(),
                "restoredorchid https://example.invalid/fixture @k44friend",
                AT,
                "UTC",
                0,
                "2024-03-07",
                9 * 60,
                bookmarkedMs = AT,
                createdMs = AT,
                updatedMs = AT,
            )
        private val person = PersonEntity(id(), "k44friend", "k44friend", "Synthetic fixture friend", createdMs = AT, updatedMs = AT)
        private val note = PersonNoteEntity(id(), person.id, body = "Private synthetic K44 note", createdMs = AT, updatedMs = AT)
        private val mention = MentionEntity(entry.id, entry.body.indexOf('@'), entry.body.length, person.id)
        private val reminder = ReminderEntity(id(), 9 * 60, 0x7f, 1, 1, AT, AT)
        private val image =
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
                try {
                    ByteArrayOutputStream()
                        .also {
                            bitmap.eraseColor(0xff7352b0.toInt())
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
        private val audio =
            HexFormat.of().parseHex(
                "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000",
            )
        private lateinit var draftId: String
        private lateinit var photoId: String
        private lateinit var clipId: String
        private lateinit var transcript: TranscriptEntity

        suspend fun seed(
            db: KladdeDatabase,
            vault: VaultSession,
        ) {
            db.peopleDao().insertPerson(person)
            db.peopleDao().insertNote(note)
            db.entryDao().insert(entry)
            db.peopleDao().insertMentions(listOf(mention))
            val entries = EntriesRepository(db)
            val draft = checkNotNull(entries.begin(DraftSlot.New))
            draftId = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = DRAFT))).stamp.id.value
            photoId = db.media.importImage(MediaOwner.Entry(entry.id), image.inputStream(), 2, 2, "image/png").id
            db.media.writeThumbnail(photoId, image.inputStream(), "image/png")
            assertEquals(
                photoId,
                FeedRepository(db)
                    .read(null)
                    .window.photoPreviews
                    .getValue(entry.id)
                    .sourceId,
            )
            clipId = db.media.importAudio(MediaOwner.Entry(entry.id), audio.inputStream(), 1, "audio/wav").id
            transcript =
                TranscriptEntity(
                    clipId,
                    "complete",
                    locale = "en",
                    engine = "offline",
                    text = "transcriptorchid",
                    updatedMs = AT,
                )
            db.mediaDao().upsertTranscript(transcript)
            db.daySourceDao().upsertReminder(reminder)
            VaultSourceConsentStore(db, vault).write(JournalSource.CALENDAR, true)
            db.preferenceDao().put(VaultPreferenceEntity(ReminderInlineCapture.PREF_KEY, "on"))
        }

        suspend fun assertPortable(open: Pair<VaultSession, KladdeDatabase>) {
            val (vault, db) = open
            assertEquals(listOf(entry), db.entryDao().getAll())
            assertEquals(listOf(person), db.peopleDao().getAllPeople())
            assertEquals(listOf(note), db.peopleDao().getAllNotes())
            assertEquals(listOf(mention), db.peopleDao().getMentionsForEntry(entry.id))
            val draft = checkNotNull(EntriesRepository(db).recover(DraftSlot.New))
            assertEquals(draftId to DRAFT, draft.stamp.id.value to draft.payload.body)
            assertEquals(listOf(photoId, clipId), db.mediaDao().getEntryMedia(entry.id).map { it.mediaId })
            assertEquals(2, db.mediaDao().getAll().size)
            assertTrue(db.mediaStorageDao().thumbnails().isEmpty())
            val timeline = FeedRepository(db).read(null).window
            assertEquals(1, timeline.attachments.getValue(entry.id).photos)
            assertTrue(timeline.photoPreviews.isEmpty())
            assertArrayEquals(image, (db.media.openMedia(photoId) as MediaReadResult.Ready).stream.use { it.readBytes() })
            assertArrayEquals(audio, (db.media.openMedia(clipId) as MediaReadResult.Ready).stream.use { it.readBytes() })
            assertEquals(listOf(transcript), db.mediaDao().getAllTranscripts())
            assertEquals(listOf(entry.id), db.searchDao().matchEntryIds("restoredorchid"))
            assertEquals(listOf(entry.id), db.searchDao().matchEntryIds("transcriptorchid"))
            assertTrue(VaultSourceConsentStore(db, vault).enabled().isEmpty())
            assertNull(db.preferenceDao().get(ReminderInlineCapture.PREF_KEY))
            assertEquals(listOf(reminder.copy(enabled = 0)), db.daySourceDao().getAllReminders())
        }
    }

    private suspend fun <T> writeVerifiedArchive(
        context: Context,
        file: File,
        seed: suspend (KladdeDatabase, VaultSession) -> T,
    ): T {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val vault =
            try {
                VaultSession(id(), key)
            } finally {
                key.fill(0)
            }
        return vault.use {
            val db = KladdeDatabaseFactory.openForSession(context, vault, VaultOpenMode.CREATE)
            val seeded = seed(db, vault)
            val noPending =
                object : BackupCaptureBoundary {
                    override val pendingCount = MutableStateFlow<Int?>(0)

                    override suspend fun beginReadySnapshot() = Closeable {}

                    override suspend fun resolvePending() = Unit
                }
            val document =
                object : NewBackupDocument {
                    override fun openNewOutput() = file.outputStream()

                    override fun reopenInput() = file.inputStream()
                }
            val snapshot = RoomBackupSnapshot(db, vault, noPending) { AT }
            assertEquals(
                BackupOutcome.Verified(AT),
                VerifyBackup(snapshot, { vault.isOpen }) {}.write(document, PHRASE.toCharArray()) {},
            )
            seeded
        }
    }

    private class Scratch(
        base: Context,
        private val root: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }

        override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)

        val vaultDirectory get() = File(noBackupFilesDir, "vault").apply { mkdirs() }

        fun generationDatabase(id: String): File {
            require(UUID.fromString(id).toString() == id)
            return getDatabasePath(KladdeDatabase.fileNameForGeneration(id))
        }
    }

    // A local service fixture auth boundary, not Android stock authentication or Keystore verification.
    private class FixtureKeys :
        KeyWrapper,
        Closeable {
        private val values = mutableMapOf<String, ByteArray>()

        override fun ensureKey(alias: String) = Unit

        override fun hasKey(alias: String) = values.containsKey(alias)

        override fun wrap(
            alias: String,
            plaintext: ByteArray,
        ): WrappedSecret {
            values.put(alias, plaintext.copyOf())?.fill(0)
            return WrappedSecret("synthetic", "synthetic")
        }

        override fun unwrap(
            alias: String,
            wrapped: WrappedSecret,
        ) = values.getValue(alias).copyOf()

        override fun close() = values.values.forEach { it.fill(0) }
    }

    private companion object {
        fun mark(
            name: String,
            event: String,
            millis: Long,
        ) {
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                Bundle().apply {
                    putString("stream", "\nK44_PORTABLE_PHASE name=$name event=$event elapsedMs=$millis\n")
                },
            )
        }

        inline fun <T> observed(
            name: String,
            block: () -> T,
        ): T {
            val start = SystemClock.elapsedRealtime()
            mark(name, "start", 0)
            return block().also { mark(name, "ok", SystemClock.elapsedRealtime() - start) }
        }

        suspend fun <T> phase(
            name: String,
            block: suspend () -> T,
        ): T {
            val start = SystemClock.elapsedRealtime()
            mark(name, "start", 0)
            try {
                return block().also { mark(name, "ok", SystemClock.elapsedRealtime() - start) }
            } catch (timeout: TimeoutCancellationException) {
                mark(name, "timeout", SystemClock.elapsedRealtime() - start)
                throw timeout
            }
        }

        const val PHRASE = "K44 service fixture archive only"
        const val AT = 1_709_802_000_000L
        const val DRAFT = "Unpublished synthetic K44 draft"
        const val CAPTURE = "new synthetic inline reply after review"

        fun id() = UUID.randomUUID().toString()
    }
}
