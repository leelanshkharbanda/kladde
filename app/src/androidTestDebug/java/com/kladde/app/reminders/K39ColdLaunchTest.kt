package com.kladde.app.reminders

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import android.util.Log
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.AtomicCaptureInboxStorage
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureKind
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.visits.VaultVisitStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

/**
 * Genuine two-process API 37 verification for K39 (mirroring K41ColdLaunchTest):
 *  1. Run seedProcessAndDeliverFirstReply in process A.
 *  2. am force-stop com.kladde.app.debug (true OS process death).
 *  3. Run verifyAfterProcessDeath in process B (asserts PID change).
 */
@RunWith(AndroidJUnit4::class)
class K39ColdLaunchTest {
    private val replyOneText = "Process-death reply one winter"
    private val replyTwoText = "Second valid reply station"
    private val sentinelText = "K39-COLD-SENTINEL-ENTRY"
    private val capturedAt = Instant.parse("2026-10-24T20:15:00Z")

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticReply") == "disposable")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun fixtureDir(app: Context): File = File(app.noBackupFilesDir, "k39-cold-fixture")

    private fun metadataFile(app: Context): File = File(app.noBackupFilesDir, "vault/metadata.json")

    private fun withRemoteInput(
        app: Context,
        grant: CaptureGrant,
        operationId: UUID,
        scheduleId: String,
        text: String,
    ) = ReminderInlineReplyIntent.build(app, grant, operationId, scheduleId).also { intent ->
        val input = RemoteInput.Builder(ReminderScheduler.KEY_INLINE_REPLY_TEXT).build()
        val results =
            Bundle().apply {
                putCharSequence(ReminderScheduler.KEY_INLINE_REPLY_TEXT, text)
            }
        RemoteInput.addResultsToIntent(arrayOf(input), intent, results)
    }

    private suspend fun deliverThroughReceiverPath(
        app: Context,
        intent: android.content.Intent,
        at: Instant,
    ): InlineReplyOutcome {
        val parsed = requireNotNull(ReminderInlineReplyIntent.parse(app, intent))
        val rawText =
            RemoteInput
                .getResultsFromIntent(intent)
                ?.getCharSequence(ReminderScheduler.KEY_INLINE_REPLY_TEXT)
                ?.toString()
        return acceptInlineReplySubmission(
            grant = parsed.grant,
            operationId = parsed.operationId,
            rawText = rawText,
            isUserUnlocked = {
                !app.isDeviceProtectedStorage &&
                    app.getSystemService(UserManager::class.java)?.isUserUnlocked == true
            },
            currentGrant = { InlineReplyGrantMirror.credentialProtected(app)?.load() },
            isAdmitted = { AndroidCaptureInboxHost.isAdmitted(app, it) },
            enqueue = { grant, op, bytes -> AndroidCaptureInboxHost.enqueue(app, grant, op, bytes) },
            now = { at },
            zone = { ZoneOffset.UTC },
        )
    }

    @Test
    fun seedProcessAndDeliverFirstReply(): Unit =
        runBlocking {
            requireDisposable()
            val app = ApplicationProvider.getApplicationContext<Context>()
            val metaPath = metadataFile(app)
            assertFalse("Refusing to overwrite existing vault metadata", metaPath.exists())
            val fixture =
                fixtureDir(app).apply {
                    deleteRecursively()
                    mkdirs()
                }

            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val op1 = UUID.randomUUID()
            val vault = VaultSession(generation, key.copyOf())
            try {
                // Publish synthetic active generation so AndroidCaptureInboxHost resolves this exact vault.
                metaPath.parentFile?.mkdirs()
                val syntheticWrap =
                    WrappedSecret(
                        ciphertextBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)),
                        ivBase64 = Base64.getEncoder().encodeToString(byteArrayOf(5, 6, 7, 8)),
                    )
                FileVaultMetadataStore(metaPath).writeAtomic(
                    WrappedVaultMetadata(generation, syntheticWrap, setupComplete = true),
                )

                val db = KladdeDatabaseFactory.openForSession(app, vault, VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val draft =
                    checkNotNull(
                        entries.begin(DraftSlot.New, EntryMoment.fromInstant(capturedAt.minusSeconds(3600), ZoneOffset.UTC)),
                    )
                val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = sentinelText, mood = 3)))
                val sentinel = entries.publish(saved.stamp) as PublishResult.Published

                val repo = ReminderRepository(db.daySourceDao(), nowMs = { capturedAt.toEpochMilli() })
                val morning = repo.save(id = "m1", minute = 8 * 60, weekdays = 0b0011111, enabled = true)
                val evening = repo.save(id = "e1", minute = 21 * 60, weekdays = ReminderRules.ALL_WEEKDAYS, enabled = true)
                assertEquals(1, morning.revision)
                assertEquals(1, evening.revision)

                val visits = VaultVisitStore(db, vault)
                val replyStore = VaultInlineReplyStore(db, vault)
                val visitGrant = checkNotNull(AndroidCaptureInboxHost.enableVisits(app, db, vault, visits))
                val replyGrant =
                    checkNotNull(
                        AndroidCaptureInboxHost.enableInlineReplies(app, db, vault, visits, replyStore),
                    )
                assertTrue(checkNotNull(InlineReplyGrantMirror.credentialProtected(app)).save(replyGrant))

                // Close vault BEFORE receiver delivery so reply arrives while vault is locked.
                vault.close()

                val intent1 = withRemoteInput(app, replyGrant, op1, "m1", replyOneText)
                val outcome1 = deliverThroughReceiverPath(app, intent1, capturedAt)
                assertEquals(InlineReplyOutcome.Queued, outcome1)

                // Confirm sealed file on disk contains no plaintext leak.
                val rawDisk = File(app.noBackupFilesDir, "sealed_captures/$generation.captures").readBytes()
                assertFalse(rawDisk.decodeToString().contains(replyOneText))

                File(fixture, "key.bin").writeBytes(key)
                File(fixture, "meta.txt").writeText(
                    listOf(
                        generation,
                        sentinel.entryId,
                        op1.toString(),
                        replyGrant.revision.toString(),
                        visitGrant.revision.toString(),
                        Process.myPid().toString(),
                    ).joinToString("\n"),
                )
                Log.i("K39Cold", "seed PASS pid=${Process.myPid()} gen=$generation sentinel=${sentinel.entryId}")
            } catch (t: Throwable) {
                vault.close()
                cleanupAll(app, generation, fixture)
                throw t
            } finally {
                key.fill(0)
            }
        }

    @Test
    fun verifyAfterProcessDeath(): Unit =
        runBlocking {
            requireDisposable()
            val app = ApplicationProvider.getApplicationContext<Context>()
            val fixture = fixtureDir(app)
            val meta = File(fixture, "meta.txt").readLines()
            val generation = meta[0]
            val sentinelId = meta[1]
            val op1 = UUID.fromString(meta[2])
            val replyRevision = meta[3].toLong()
            val visitRevision = meta[4].toLong()
            val seedPid = meta[5].toInt()
            val currentPid = Process.myPid()
            assertFalse("Must execute in a fresh OS process (seedPid=$seedPid, currentPid=$currentPid)", seedPid == currentPid)

            val key = File(fixture, "key.bin").readBytes()
            val replyGrant = CaptureGrant(generation, CaptureKind.INLINE_REPLY, replyRevision)
            val visitGrant = CaptureGrant(generation, CaptureKind.VISIT, visitRevision)
            val storage = checkNotNull(AtomicCaptureInboxStorage.credentialProtected(app, generation))
            var vault: VaultSession? = null
            try {
                // Duplicate receiver event delivery AFTER genuine process death while vault is locked.
                val replayIntent = withRemoteInput(app, replyGrant, op1, "m1", replyOneText)
                assertEquals(InlineReplyOutcome.AlreadyQueued, deliverThroughReceiverPath(app, replayIntent, capturedAt))
                assertEquals(InlineReplyOutcome.AlreadyQueued, deliverThroughReceiverPath(app, replayIntent, capturedAt))
                assertEquals(1, storage.load().pending.size)

                // Unlock vault and settle via canonical AndroidCaptureInboxHost.
                val session = VaultSession(generation, key.copyOf()).also { vault = it }
                val db = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.EXISTING)
                val visits = VaultVisitStore(db, session)
                val replyStore = VaultInlineReplyStore(db, session)
                val inboxSession =
                    checkNotNull(
                        AndroidCaptureInboxHost.attachOnUnlock(app, db, session, visits, replyStore),
                    )
                val resolved = inboxSession.resolvePending()
                assertTrue("Expected op1 settled (got $resolved)", storage.load().pending.isEmpty())
                assertEquals(2, db.entryDao().countAll()) // sentinel + 1 inline reply
                assertTrue(db.captureReceiptDao().exists("inline_reply:$op1"))

                val search = SearchRepository(db, session)
                val winterHits = search.search(SearchRequest(query = "winter"))
                assertEquals(1, winterHits.matches.size)
                assertEquals(replyOneText, db.entryDao().getById(winterHits.matches.single().entryId)?.body)

                // Evict recentReceipts and replay the exact same receiver event again; Room receipt prevents dup.
                storage.store(storage.load().copy(recentReceipts = emptyMap()))
                assertEquals(InlineReplyOutcome.Queued, deliverThroughReceiverPath(app, replayIntent, capturedAt))
                inboxSession.resolvePending()
                assertTrue(storage.load().pending.isEmpty())
                assertEquals(2, db.entryDao().countAll())
                assertEquals(1, search.search(SearchRequest(query = "winter")).matches.size)

                // Next valid operation with fresh operation ID succeeds and is searchable.
                val op2 = UUID.randomUUID()
                val intent2 = withRemoteInput(app, replyGrant, op2, "m1", replyTwoText)
                assertEquals(InlineReplyOutcome.Queued, deliverThroughReceiverPath(app, intent2, capturedAt.plusSeconds(60)))
                inboxSession.resolvePending()
                assertTrue(storage.load().pending.isEmpty())
                assertEquals(3, db.entryDao().countAll())
                assertTrue(db.captureReceiptDao().exists("inline_reply:$op2"))
                val stationHits = search.search(SearchRequest(query = "station"))
                assertEquals(1, stationHits.matches.size)
                assertEquals(replyTwoText, db.entryDao().getById(stationHits.matches.single().entryId)?.body)

                // Two persisted schedules survived death; editing m1 isolates e1.
                val repo = ReminderRepository(db.daySourceDao(), nowMs = { capturedAt.toEpochMilli() + 120_000L })
                val loaded = repo.getAllReminders()
                assertEquals(2, loaded.size)
                val editedMorning = repo.save(id = "m1", minute = 9 * 60, weekdays = 0b0011111, enabled = true)
                assertEquals(2, editedMorning.revision)
                val reloadedEvening = repo.getAllReminders().first { it.id == "e1" }
                assertEquals(1, reloadedEvening.revision)
                assertEquals(21 * 60, reloadedEvening.minute)

                // Unrelated sentinel entry remains completely unchanged.
                val sentinel = db.entryDao().getById(sentinelId)
                assertNotNull(sentinel)
                assertEquals(sentinelText, sentinel!!.body)
                assertEquals(3, sentinel.mood)

                // Joint visit/reply revocation independence across process death.
                assertTrue(AndroidCaptureInboxHost.isAdmitted(app, visitGrant))
                assertTrue(AndroidCaptureInboxHost.isAdmitted(app, replyGrant))
                assertTrue(AndroidCaptureInboxHost.stopVisits(app, session))
                assertFalse(AndroidCaptureInboxHost.isAdmitted(app, visitGrant))
                assertTrue(AndroidCaptureInboxHost.isAdmitted(app, replyGrant))
                assertTrue(AndroidCaptureInboxHost.stopInlineReplies(app, session))
                assertFalse(AndroidCaptureInboxHost.isAdmitted(app, replyGrant))

                Log.i(
                    "K39Cold",
                    "verify PASS seedPid=$seedPid currentPid=$currentPid entries=3 sentinelIntact=true visitRevokeIsolated=true",
                )
            } finally {
                vault?.close()
                key.fill(0)
                cleanupAll(app, generation, fixture)
            }
        }

    private fun cleanupAll(
        app: Context,
        generation: String,
        fixture: File,
    ) {
        InlineReplyGrantMirror.credentialProtected(app)?.clear()
        val meta = metadataFile(app)
        meta.delete()
        File(meta.parentFile, "metadata.created").delete()
        for (suffix in listOf("", ".bak", ".new")) {
            File(app.noBackupFilesDir, "sealed_captures/$generation.captures$suffix").delete()
            File(app.noBackupFilesDir, "sealed_captures/$generation.public$suffix").delete()
            File(app.noBackupFilesDir, "visit_registration/$generation$suffix").delete()
        }
        app.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
        fixture.deleteRecursively()
    }
}
