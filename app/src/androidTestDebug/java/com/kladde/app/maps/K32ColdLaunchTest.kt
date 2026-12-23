package com.kladde.app.maps

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.design.KladdeTheme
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Properties
import java.util.UUID

/**
 * Genuine two-process API 37 cold-restart verification for K32 (mirroring K39ColdLaunchTest):
 *  1. Run seedTwoEntriesPhotoAndSentinel in process A.
 *  2. am force-stop com.kladde.app.debug (true OS process death).
 *  3. Run verifyAfterProcessDeath in process B (asserts PID change, real Room MapRepository
 *     returning 2 entries + attached photo, unrelated sentinel intact, each member opening
 *     its intended destination incl. attachment, and camera/scope retained across return).
 */
@RunWith(AndroidJUnit4::class)
class K32ColdLaunchTest {
    @get:Rule val compose = createComposeRule()

    private val entry1Label = "Cold launch harbor"
    private val entry2Label = "Cold launch bakery"
    private val sentinelBody = "K32-COLD-SENTINEL-UNPLACED"

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticMap") == "disposable")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun fixtureFile(app: Context): File = File(File(app.noBackupFilesDir, "k32-cold-fixture"), "state.properties")

    @Test
    fun seedTwoEntriesPhotoAndSentinel(): Unit =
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
            val photo1Id = UUID.randomUUID().toString()
            val photo2Id = UUID.randomUUID().toString()
            val at = Instant.parse("2026-10-21T09:00:00Z")
            val seedPid = Process.myPid()

            VaultSession(generation, key.copyOf()).use { session ->
                val db = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)

                val e1 = publishEntry(entries, entry1Label, at)
                db.entryPlaceDao().upsert(
                    EntryPlaceEntity(e1, 525_200_000, 134_050_000, label = entry1Label, source = "manual", accuracyM = 10f),
                )
                db.mediaDao().insert(
                    MediaEntity(
                        id = photo1Id,
                        kind = "image",
                        mime = "image/png",
                        byteCount = 128L,
                        widthPx = 16,
                        heightPx = 16,
                        createdMs = at.toEpochMilli(),
                    ),
                )
                db.mediaDao().insert(
                    MediaEntity(
                        id = photo2Id,
                        kind = "image",
                        mime = "image/png",
                        byteCount = 256L,
                        widthPx = 32,
                        heightPx = 32,
                        createdMs = at.toEpochMilli() + 1_000L,
                    ),
                )
                db.mediaDao().insertEntryMedia(
                    listOf(
                        EntryMediaEntity(entryId = e1, position = 0, mediaId = photo1Id),
                        EntryMediaEntity(entryId = e1, position = 1, mediaId = photo2Id),
                    ),
                )

                val e2 = publishEntry(entries, entry2Label, at.plusSeconds(300))
                db.entryPlaceDao().upsert(
                    EntryPlaceEntity(e2, 525_202_000, 134_052_000, label = entry2Label, source = "manual", accuracyM = 10f),
                )

                val sentinelId = publishEntry(entries, sentinelBody, at.plusSeconds(600))

                val props =
                    Properties().apply {
                        setProperty("seedPid", seedPid.toString())
                        setProperty("generation", generation)
                        setProperty("key", Base64.getEncoder().encodeToString(key))
                        setProperty("entry1Id", e1)
                        setProperty("entry2Id", e2)
                        setProperty("photo1Id", photo1Id)
                        setProperty("photo2Id", photo2Id)
                        setProperty("sentinelId", sentinelId)
                    }
                file.outputStream().use { props.store(it, "K32 cold-launch fixture") }
                Log.i(
                    "K32_COLD",
                    "seeded pid=$seedPid gen=$generation e1=$e1 e2=$e2 " +
                        "photo1=$photo1Id photo2=$photo2Id sentinel=$sentinelId",
                )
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
            assertTrue("Missing K32 cold-launch fixture", file.exists())
            val props = Properties().apply { file.inputStream().use(::load) }

            val seedPid = props.getProperty("seedPid").toInt()
            val generation = props.getProperty("generation")
            val key = Base64.getDecoder().decode(props.getProperty("key"))
            val entry1Id = props.getProperty("entry1Id")
            val entry2Id = props.getProperty("entry2Id")
            val photo1Id = props.getProperty("photo1Id")
            val photo2Id = props.getProperty("photo2Id")
            val sentinelId = props.getProperty("sentinelId")
            val verifyPid = Process.myPid()

            assertNotEquals("Process must have changed after force-stop", seedPid, verifyPid)

            try {
                VaultSession(generation, key.copyOf()).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.EXISTING)
                    val repo = MapRepository(db, session)
                    val points = repo.observePoints(MapScope.Journal).first()

                    // 2 entries + 2 distinct attached photos on e1 = 4 MapPoints forming 1 cluster of 4
                    assertEquals(4, points.size)
                    assertEquals(
                        setOf("entry:$entry1Id", "entry:$entry2Id", "photo:$photo1Id", "photo:$photo2Id"),
                        points.map { it.id }.toSet(),
                    )
                    val clusters = LocalMapClusterer.cluster(points)
                    assertEquals(1, clusters.size)
                    assertEquals(4, clusters.single().count)

                    // Unrelated sentinel entry is intact and not plotted
                    val sentinel = db.entryDao().getById(sentinelId)
                    assertNotNull(sentinel)
                    assertEquals(sentinelBody, sentinel?.body)
                    assertTrue(points.none { it.entryId == sentinelId })

                    // Both distinct attached photos resolve to their exact mediaIds on e1
                    val linked1 = db.mediaDao().findLinkedPhoto(entry1Id, photo1Id)
                    val linked2 = db.mediaDao().findLinkedPhoto(entry1Id, photo2Id)
                    assertNotNull(linked1)
                    assertNotNull(linked2)
                    assertEquals(photo1Id, linked1?.mediaId)
                    assertEquals(photo2Id, linked2?.mediaId)
                    assertNotEquals(linked1?.mediaId, linked2?.mediaId)

                    // Render MapScreenContent, open all 4 members, verify exact entryId AND exact mediaId routing
                    val cameraStore = MapCameraStore()
                    val openedDestinations = mutableListOf<String>()
                    compose.setContent {
                        KladdeTheme {
                            MapScreenContent(
                                scope = MapScope.Journal,
                                points = points,
                                tilesEnabled = false,
                                cameraStore = cameraStore,
                                onClose = {},
                                onOpenEntry = { openedDestinations += "entry:$it" },
                                onOpenPhoto = { entryId, mediaId -> openedDestinations += "photo:$entryId:$mediaId" },
                            )
                        }
                    }

                    compose.onNodeWithText("4").assertIsDisplayed().performClick()
                    compose.onNodeWithText("4 items").assertIsDisplayed()
                    val savedCamera = cameraStore.cameraFor(MapScope.Journal)
                    val savedCluster = cameraStore.selectedClusterFor(MapScope.Journal)
                    assertNotNull(savedCamera)
                    assertNotNull(savedCluster)

                    val openButtons = compose.onAllNodesWithText("Open")
                    assertEquals(3, openButtons.fetchSemanticsNodes().size)
                    openButtons[0].performClick()
                    openButtons[1].performClick()
                    openButtons[2].performClick()
                    // Scroll the 260dp-capped LazyColumn to reach the 4th member row (second distinct photo on e1)
                    compose
                        .onNode(
                            androidx.compose.ui.test
                                .hasScrollAction(),
                        ).performScrollToIndex(3)
                    compose.waitForIdle()
                    val afterScroll = compose.onAllNodesWithText("Open")
                    afterScroll[afterScroll.fetchSemanticsNodes().size - 1].performClick()

                    assertEquals(
                        setOf(
                            "entry:$entry1Id",
                            "entry:$entry2Id",
                            "photo:$entry1Id:$photo1Id",
                            "photo:$entry1Id:$photo2Id",
                        ),
                        openedDestinations.toSet(),
                    )
                    assertEquals(4, openedDestinations.size)
                    // Camera and selected cluster remain preserved across opens
                    assertEquals(savedCamera, cameraStore.cameraFor(MapScope.Journal))
                    assertEquals(savedCluster, cameraStore.selectedClusterFor(MapScope.Journal))

                    // Removing photo1Id must NOT fall back to photo2Id when resolving exact EntryPhoto route
                    db.mediaDao().clearEntryMedia(entry1Id)
                    db.mediaDao().insertEntryMedia(listOf(EntryMediaEntity(entryId = entry1Id, position = 0, mediaId = photo2Id)))
                    db.mediaDao().deleteById(photo1Id)
                    org.junit.Assert.assertNull(db.mediaDao().findLinkedPhoto(entry1Id, photo1Id))
                    assertEquals(photo2Id, db.mediaDao().findLinkedPhoto(entry1Id, photo2Id)?.mediaId)

                    Log.i(
                        "K32_COLD",
                        "verified seedPid=$seedPid verifyPid=$verifyPid points=${points.size} " +
                            "opened=$openedDestinations sentinelOk=true distinctPhotosOk=true " +
                            "noFallbackOnDelete=true cameraRetained=true",
                    )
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
