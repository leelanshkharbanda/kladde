package com.kladde.app.memories

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.util.Base64
import java.util.Properties
import java.util.UUID

/**
 * Genuine two-process API 37 cold-restart verification for K34 lane 10:
 *  1. Run seedAnniversariesAndSentinel in process A.
 *  2. am force-stop com.kladde.app.debug (true OS process death).
 *  3. Run verifyAfterProcessDeath in process B.
 */
@RunWith(AndroidJUnit4::class)
class K34ColdLaunchTest {
    private val sentinelBody = "K34-COLD-SENTINEL-UNRELATED"

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticMemories") == "disposable")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun fixtureFile(app: Context): File = File(File(app.noBackupFilesDir, "k34-cold-fixture"), "state.properties")

    @Test
    fun seedAnniversariesAndSentinel(): Unit =
        runBlocking {
            requireDisposable()
            val app = ApplicationProvider.getApplicationContext<Context>()
            val file = fixtureFile(app)
            file.parentFile?.apply {
                deleteRecursively()
                mkdirs()
            }

            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val mediaId = UUID.randomUUID().toString()
            val seedPid = Process.myPid()

            VaultSession(generation, key.copyOf()).use { session ->
                val db = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val priorId = publishEntry(entries, "Past anniversary with attachment", Instant.parse("2024-10-21T09:00:00Z"))
                publishEntry(entries, "Current year excluded", Instant.parse("2026-10-21T09:00:00Z"))
                val sentinelId = publishEntry(entries, sentinelBody, Instant.parse("2025-07-04T15:00:00Z"))

                db.mediaDao().insert(
                    MediaEntity(
                        id = mediaId,
                        kind = "image",
                        mime = "image/png",
                        byteCount = 128L,
                        widthPx = 16,
                        heightPx = 16,
                        createdMs = Instant.parse("2024-10-21T09:00:00Z").toEpochMilli(),
                    ),
                )
                db.mediaDao().insertEntryMedia(listOf(EntryMediaEntity(entryId = priorId, position = 0, mediaId = mediaId)))

                val props =
                    Properties().apply {
                        setProperty("seedPid", seedPid.toString())
                        setProperty("generation", generation)
                        setProperty("key", Base64.getEncoder().encodeToString(key))
                        setProperty("priorId", priorId)
                        setProperty("mediaId", mediaId)
                        setProperty("sentinelId", sentinelId)
                    }
                file.outputStream().use { props.store(it, "K34 cold-launch fixture") }
                Log.i("K34_COLD", "seeded pid=$seedPid gen=$generation prior=$priorId media=$mediaId sentinel=$sentinelId")
            }
            key.fill(0)
            Unit
        }

    @Test
    fun verifyAfterProcessDeath(): Unit =
        runBlocking {
            requireDisposable()
            val app = ApplicationProvider.getApplicationContext<Context>()
            val file = fixtureFile(app)
            assertTrue("Missing K34 cold-launch fixture", file.exists())
            val props = Properties().apply { file.inputStream().use(::load) }

            val seedPid = props.getProperty("seedPid").toInt()
            val generation = props.getProperty("generation")
            val key = Base64.getDecoder().decode(props.getProperty("key"))
            val priorId = props.getProperty("priorId")
            val mediaId = props.getProperty("mediaId")
            val sentinelId = props.getProperty("sentinelId")
            val verifyPid = Process.myPid()

            assertNotEquals("Process must have changed after force-stop", seedPid, verifyPid)

            try {
                VaultSession(generation, key.copyOf()).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.EXISTING)
                    val target = Anniversary(MonthDay.of(10, 21), LocalDate.parse("2026-10-21"), ZoneOffset.UTC)
                    val posts = MemoriesRepository(db, session).observe(target).first()
                    val groups = groupMemories(target, posts, emptyMap())

                    assertEquals(listOf(LocalDate.parse("2024-10-21")), groups.map { it.date })
                    assertEquals(
                        priorId,
                        groups
                            .single()
                            .posts
                            .single()
                            .id,
                    )
                    assertNotNull(db.mediaDao().findLinkedPhoto(priorId, mediaId))
                    assertEquals(sentinelBody, db.entryDao().getById(sentinelId)?.body)
                    Log.i("K34_COLD", "verified seedPid=$seedPid verifyPid=$verifyPid prior=$priorId sentinelOk=true")
                }
            } finally {
                key.fill(0)
                file.parentFile?.deleteRecursively()
                app.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }

    private suspend fun publishEntry(
        entries: EntriesRepository,
        body: String,
        at: Instant,
    ): String {
        val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(at, ZoneOffset.UTC)))
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }
}
