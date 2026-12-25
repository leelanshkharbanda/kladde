package com.kladde.app.entries

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.withPngMarker
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class EntriesLiveEvidenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()
    private val generation by lazy { UUID.fromString(checkNotNull(args.getString("fixture"))).toString() }
    private val marker by lazy { "K09Fixture-$generation" }
    private val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:29:00Z"), ZoneId.of("Asia/Kolkata"))
    private val png by lazy {
        ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
            output.toByteArray().withPngMarker(marker)
        }
    }

    @Test
    fun scenario() =
        runBlocking {
            assumeTrue(args.getString("fixture") != null)
            when (checkNotNull(args.getString("scenario"))) {
                "seed" -> {
                    vault(VaultOpenMode.CREATE) {
                        seed()
                        status("seeded")
                    }
                }

                "commit" -> {
                    vault(VaultOpenMode.EXISTING) {
                        status("commit_ns:${publishActive()}")
                        verifyPublished()
                    }
                }

                "verify" -> {
                    vault(VaultOpenMode.EXISTING) { verifyPublished() }
                }

                "stop-pending" -> {
                    vault(VaultOpenMode.EXISTING) {
                        withTransaction<Unit> {
                            publishActive()
                            hold("pending")
                        }
                    }
                }

                "stop-committed" -> {
                    vault(VaultOpenMode.EXISTING) {
                        publishActive()
                        hold("committed")
                    }
                }

                "recover-pending" -> {
                    vault(VaultOpenMode.EXISTING) {
                        check(entryDao().countAll() == 0)
                        check(searchDao().matchEntryIds("journalwitness").isEmpty())
                        publishActive()
                        verifyPublished()
                    }
                }

                "timing" -> {
                    try {
                        vault(VaultOpenMode.CREATE) { timing() }
                    } finally {
                        context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                        File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                    }
                }

                else -> {
                    error("Unknown K09 scenario")
                }
            }
            Unit
        }

    private suspend fun KladdeDatabase.seed(): JournalDraft {
        val repo = EntriesRepository(this)
        check(repo.readPage(1).isEmpty() && repo.recover(DraftSlot.New) == null)
        val initial = checkNotNull(repo.begin(DraftSlot.New, moment))
        val mediaRecord = media.importImage(MediaOwner.Draft(initial.stamp.id.value), png.inputStream(), 1, 1)
        val body = "journalwitness ☕😀 $marker"
        return checkNotNull(repo.autosave(initial.stamp.id, 2, DraftPayload(moment, body, selection = TextSelection(4, 2))))
            .also { check(it.stamp.mediaIds == listOf(mediaRecord.id)) }
    }

    private suspend fun KladdeDatabase.publishActive(): Long {
        val repo = EntriesRepository(this)
        val draft = checkNotNull(repo.recover(DraftSlot.New))
        check(marker in draft.payload.body && draft.payload.selection == TextSelection(4, 2))
        check(draft.payload.moment == moment)
        checkAttachment(draft.stamp.mediaIds.single())
        val start = SystemClock.elapsedRealtimeNanos()
        check(repo.publish(draft.stamp) == PublishResult.Published(draft.stamp.id.value, moment.localDay))
        return SystemClock.elapsedRealtimeNanos() - start
    }

    private suspend fun KladdeDatabase.verifyPublished() {
        val repo = EntriesRepository(this)
        val entry = repo.readPage(2).single()
        check(marker in entry.body && entry.localDay == moment.localDay && entry.occurredMs == moment.occurredMs)
        check(searchDao().matchEntryIds("journalwitness") == listOf(entry.id))
        val owned = mediaDao().getEntryMedia(entry.id)
        check(owned.single().position == 0)
        checkAttachment(owned.single().mediaId)
        val old = DraftStamp(DraftId(entry.id), 2, owned.map { it.mediaId })
        check(repo.publish(old) == PublishResult.Published(entry.id, entry.localDay))
        check(repo.autosave(old.id, 3, DraftPayload(moment, "obsolete fixture callback")) == null)
        check(repo.recover(DraftSlot.New) == null && repo.readPage(2).size == 1)
        status("one_entry_no_draft_search_and_media_intact")
    }

    private suspend fun KladdeDatabase.timing() =
        coroutineScope {
            val saved = seed()
            val repo = EntriesRepository(this@timing)
            val observed =
                async {
                    val row = repo.observeEntry(saved.stamp.id.value).filterNotNull().first()
                    check(row.localDay == moment.localDay)
                    SystemClock.elapsedRealtimeNanos()
                }
            val start = SystemClock.elapsedRealtimeNanos()
            check(repo.publish(saved.stamp) is PublishResult.Published)
            val receipt = SystemClock.elapsedRealtimeNanos() - start
            val visible = withTimeout(10_000) { observed.await() } - start
            check(receipt > 0 && visible > 0)
            status("timing:$receipt:$visible")
            verifyPublished()
        }

    private suspend fun KladdeDatabase.checkAttachment(id: String) {
        val ready = media.openMedia(id) as MediaReadResult.Ready
        check(ready.stream.use { it.readBytes().contentEquals(png) })
    }

    private fun hold(phase: String): Nothing {
        status("hold:$phase")
        CountDownLatch(1).await(100, TimeUnit.SECONDS)
        error("Fixture process was not stopped")
    }

    private fun status(value: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(
            1,
            Bundle().apply { putString("K09_EVIDENCE", "${Process.myPid()}:$value") },
        )

    private suspend fun vault(
        mode: VaultOpenMode,
        action: suspend KladdeDatabase.() -> Unit,
    ) {
        val fixtureSecret = MessageDigest.getInstance("SHA-256").digest("K09 test fixture $generation".encodeToByteArray())
        try {
            VaultSession(generation, fixtureSecret).use { session ->
                KladdeDatabaseFactory.openForSession(context, session, mode).action()
            }
        } finally {
            fixtureSecret.fill(0)
        }
    }
}
