package com.kladde.app.visits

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
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class SealedVisitRoundTripTest {
    @Test fun twoSyntheticSealedSamplesCommitOneVisitAndExactReceiptsAfterFreshOpen() =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticVisit") == "disposable")
            assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
            val app = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val storage = checkNotNull(AtomicCaptureInboxStorage.credentialProtected(app, generation))
            val first = Instant.parse("2026-12-18T23:57:00Z")
            val midnight = Instant.parse("2026-12-19T00:00:00Z")
            val second = first.plusSeconds(8 * 60L)
            val now = second.plusSeconds(2 * 60 * 60L)
            val coarse = checkNotNull(VisitFix.coarse(0.123232, 0.654321, 180f))
            val visits =
                listOf(first, second).map { at ->
                    VisitSample(UUID.randomUUID(), at, ZoneOffset.UTC, coarse)
                }
            var public: ByteArray? = null
            var vault: VaultSession? = null
            try {
                val configured = VaultSession(generation, key).also { vault = it }
                val created = KladdeDatabaseFactory.openForSession(app, configured, VaultOpenMode.CREATE)
                val publicBytes = checkNotNull(VaultCaptureKeys(created, configured).publicKeyForOptIn(false))
                public = publicBytes
                val writer = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(publicBytes)) { it == generation }
                val exactGrant = checkNotNull(writer.activateVisits())
                configured.close()
                vault = null

                for (visit in visits) {
                    val body = VisitCapturePayload.encode(visit)
                    try {
                        assertEquals(CaptureAdmission.Queued, writer.enqueue(exactGrant, visit.operation, body))
                    } finally {
                        body.fill(0)
                    }
                }
                assertEquals(2, storage.load().pending.size)

                val reopened = VaultSession(generation, key).also { vault = it }
                val opened = KladdeDatabaseFactory.openForSession(app, reopened, VaultOpenMode.EXISTING)
                val store = VaultVisitStore(opened, reopened)
                val freshInbox = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(publicBytes)) { it == generation }
                val reader =
                    checkNotNull(
                        VaultCaptureKeys(opened, reopened).openInbox(
                            freshInbox,
                            RoomCaptureWriter(opened, reopened, store) { now.toEpochMilli() },
                        ),
                    )
                reader.use {
                    assertEquals(CaptureResolution(2, 0), it.resolvePending())
                    assertTrue(storage.load().pending.isEmpty())
                    val finalized = store.overlapping(first.minusSeconds(1), second.plusSeconds(1)).single()
                    assertEquals(visits.first().operation, finalized.id)
                    assertEquals(first, finalized.start)
                    assertEquals(second, finalized.end)
                    assertEquals(coarse, finalized.fix)
                    val beforeMidnight = store.overlapping(midnight.minusSeconds(24 * 60 * 60L), midnight)
                    val afterMidnight = store.overlapping(midnight, midnight.plusSeconds(24 * 60 * 60L))
                    assertEquals(listOf(finalized.id), beforeMidnight.map { row -> row.id })
                    assertEquals(listOf(finalized.id), afterMidnight.map { row -> row.id })
                    for (visit in visits) {
                        assertTrue(opened.captureReceiptDao().exists("visit:${visit.operation}"))
                        val replay = VisitCapturePayload.encode(visit)
                        try {
                            assertEquals(CaptureAdmission.AlreadyQueued, freshInbox.enqueue(exactGrant, visit.operation, replay))
                        } finally {
                            replay.fill(0)
                        }
                    }
                    assertEquals(CaptureResolution(0, 0), it.resolvePending())
                    assertEquals(1, store.overlapping(first.minusSeconds(1), second.plusSeconds(1)).size)
                }
            } finally {
                vault?.close()
                public?.fill(0)
                key.fill(0)
                app.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                val ownQueue = File(app.noBackupFilesDir, "sealed_captures/$generation.captures")
                for (suffix in listOf("", ".bak", ".new")) File(ownQueue.path + suffix).delete()
            }
            Unit
        }
}
