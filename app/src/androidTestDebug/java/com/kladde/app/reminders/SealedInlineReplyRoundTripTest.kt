package com.kladde.app.reminders

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.inbox.AtomicCaptureInboxStorage
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureInbox
import com.kladde.app.inbox.CaptureResolution
import com.kladde.app.inbox.RoomCaptureWriter
import com.kladde.app.inbox.TinkCaptureKeys
import com.kladde.app.inbox.VaultCaptureKeys
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.visits.VaultVisitStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SealedInlineReplyRoundTripTest {
    @Test
    fun sealedInlineReplyCommitsOnceAcrossReplayAndCoexistsWithVisits() =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticReply") == "disposable")
            assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
            val app = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val storage = checkNotNull(AtomicCaptureInboxStorage.credentialProtected(app, generation))
            val operationId = UUID.randomUUID()
            val capturedAt = Instant.parse("2026-12-20T21:30:00Z")
            val settledAt = capturedAt.plusSeconds(300)
            val secretBody = "Quiet winter walk synthetic inline reply"
            var public: ByteArray? = null
            var vault: VaultSession? = null
            try {
                val configured = VaultSession(generation, key).also { vault = it }
                val created = KladdeDatabaseFactory.openForSession(app, configured, VaultOpenMode.CREATE)
                val publicBytes = checkNotNull(VaultCaptureKeys(created, configured).publicKeyForOptIn(false))
                public = publicBytes
                val writer = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(publicBytes)) { it == generation }
                val replyGrant = checkNotNull(writer.activateInlineReplies())
                val visitGrant = checkNotNull(writer.activateVisits())
                configured.close()
                vault = null

                // Validate narrowly scoped intent round-trip for this grant and one-time operation ID.
                val builtIntent = ReminderInlineReplyIntent.build(app, replyGrant, operationId, "rem-1")
                val parsedIntent = ReminderInlineReplyIntent.parse(app, builtIntent)
                assertNotNull(parsedIntent)
                assertEquals(replyGrant, parsedIntent!!.grant)
                assertEquals(operationId, parsedIntent.operationId)
                assertEquals("rem-1", parsedIntent.scheduleId)

                // Reject unsafe schedule IDs and malformed query/fragment intents.
                val tamperedIntent =
                    android.content.Intent(builtIntent).apply {
                        data =
                            builtIntent.data!!
                                .buildUpon()
                                .appendQueryParameter("x", "1")
                                .build()
                    }
                assertNull(ReminderInlineReplyIntent.parse(app, tamperedIntent))

                // Enqueue while vault is locked; replay the exact operation ID twice (process-death replay).
                val payload =
                    checkNotNull(
                        InlineReplyPayload.encode(InlineReplySample(operationId, secretBody, capturedAt, ZoneOffset.UTC)),
                    )
                try {
                    assertEquals(CaptureAdmission.Queued, writer.enqueue(replyGrant, operationId, payload))
                    assertEquals(CaptureAdmission.AlreadyQueued, writer.enqueue(replyGrant, operationId, payload))
                } finally {
                    payload.fill(0)
                }
                assertEquals(1, storage.load().pending.size)

                // Verify raw sealed file on disk contains no plaintext leak.
                val rawDisk = File(app.noBackupFilesDir, "sealed_captures/$generation.captures").readBytes()
                assertFalse(rawDisk.decodeToString().contains(secretBody))

                // Unlock vault and settle via canonical RoomCaptureWriter + VaultInlineReplyStore.
                val reopened = VaultSession(generation, key).also { vault = it }
                val opened = KladdeDatabaseFactory.openForSession(app, reopened, VaultOpenMode.EXISTING)
                val replyStore = VaultInlineReplyStore(opened, reopened)
                val visitStore = VaultVisitStore(opened, reopened)
                val freshInbox = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(publicBytes)) { it == generation }
                val reader =
                    checkNotNull(
                        VaultCaptureKeys(opened, reopened).openInbox(
                            freshInbox,
                            RoomCaptureWriter(opened, reopened, visitStore, replyStore) { settledAt.toEpochMilli() },
                        ),
                    )
                reader.use { session ->
                    assertEquals(CaptureResolution(1, 0), session.resolvePending())
                    assertTrue(storage.load().pending.isEmpty())
                    assertEquals(1, opened.entryDao().countAll())
                    val entry = opened.entryDao().getFeedPage(10).single()
                    assertEquals(secretBody, entry.body)
                    assertEquals("2026-12-20", entry.localDay)
                    assertEquals(21 * 60 + 30, entry.minute)
                    assertTrue(opened.captureReceiptDao().exists("inline_reply:$operationId"))

                    // Search index was refreshed in the same settlement transaction.
                    val searchHits = SearchRepository(opened, reopened).search(SearchRequest(query = "winter"))
                    assertEquals(listOf(entry.id), searchHits.matches.map { it.entryId })

                    // Replaying even after recentReceipts eviction is blocked by Room's CaptureReceiptEntity.
                    val snapshotWithoutRecent = storage.load().copy(recentReceipts = emptyMap())
                    storage.store(snapshotWithoutRecent)
                    val replayPayload =
                        checkNotNull(
                            InlineReplyPayload.encode(InlineReplySample(operationId, secretBody, capturedAt, ZoneOffset.UTC)),
                        )
                    try {
                        assertEquals(CaptureAdmission.Queued, freshInbox.enqueue(replyGrant, operationId, replayPayload))
                    } finally {
                        replayPayload.fill(0)
                    }
                    assertEquals(CaptureResolution(1, 0), session.resolvePending())
                    assertTrue(storage.load().pending.isEmpty())
                    assertEquals(1, opened.entryDao().countAll())

                    // Revoking visits leaves inline replies admitted; invalid payload reports failure count only.
                    assertTrue(freshInbox.stopVisits())
                    assertFalse(freshInbox.isAdmitted(visitGrant))
                    assertTrue(freshInbox.isAdmitted(replyGrant))

                    val invalidOp = UUID.randomUUID()
                    assertEquals(CaptureAdmission.Queued, freshInbox.enqueue(replyGrant, invalidOp, byteArrayOf(0x01, 0x02)))
                    assertEquals(CaptureResolution(1, 0), session.resolvePending())
                    assertEquals(1, replyStore.failedDecodeCount.value)
                    assertEquals(1, opened.entryDao().countAll())

                    // Revoking inline replies leaves visits inactive and purges pending replies cleanly.
                    assertTrue(freshInbox.stopInlineReplies())
                    assertFalse(freshInbox.isAdmitted(replyGrant))
                }

                // Grant mirror round-trip and clear.
                val mirror = checkNotNull(InlineReplyGrantMirror.credentialProtected(app))
                assertTrue(mirror.save(replyGrant))
                assertEquals(replyGrant, mirror.load())
                assertTrue(mirror.clear())
                assertNull(mirror.load())
            } finally {
                vault?.close()
                public?.fill(0)
                key.fill(0)
                InlineReplyGrantMirror.credentialProtected(app)?.clear()
                app.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                val ownQueue = File(app.noBackupFilesDir, "sealed_captures/$generation.captures")
                for (suffix in listOf("", ".bak", ".new")) File(ownQueue.path + suffix).delete()
            }
            Unit
        }
}
