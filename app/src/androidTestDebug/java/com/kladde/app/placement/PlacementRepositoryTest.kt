package com.kladde.app.placement

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.PlaceSource
import com.kladde.app.database.PlacementMigration
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PlacementRepositoryTest {
    @get:Rule
    val migrations =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            KladdeDatabase::class.java,
            emptyList(),
            FrameworkSQLiteOpenHelperFactory(),
        )

    @Test
    fun recoveredManualDateAndClearWinAgainstTheSameAttachedPhoto() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
            try {
                val repo = EntriesRepository(database)
                val initial = journalMoment("2026-11-01T04:55:00Z")
                val photoTime = journalMoment("2026-10-31T23:30:00Z")
                val manualTime = journalMoment("2026-11-01T06:30:15Z")
                val photoPlace = DraftPlace(120_000_000, 340_000_000, PlaceSource.PHOTO.code)
                val label = DraftPlace(null, null, PlaceSource.MANUAL.code, "Atrium")
                val draft = checkNotNull(repo.begin(DraftSlot.New, initial))
                val photoId = "synthetic-photo-metadata"
                database.mediaDao().insert(MediaEntity(photoId, "image", "image/png", 8, 1, 1, createdMs = 1))
                database.draftDao().insertDraftMedia(listOf(DraftMediaEntity(draft.stamp.id.value, 0, photoId)))
                val attached = checkNotNull(repo.recover(DraftSlot.New))

                val suggested = checkNotNull(repo.applyDraftPhotoMetadata(attached.stamp, photoId, photoTime, photoPlace))
                assertEquals(photoTime, suggested.payload.moment)
                assertEquals(photoPlace, suggested.payload.place)

                val placed = checkNotNull(repo.applyPlacement(PlacementChange.Both(suggested.stamp, manualTime, label)))
                assertEquals(label, repo.recover(DraftSlot.New)?.payload?.place)
                val cleared = checkNotNull(repo.applyPlacement(PlacementChange.Place(placed.stamp, null)))
                assertNull(repo.applyDraftPhotoMetadata(placed.stamp, photoId, photoTime, photoPlace))

                val recovered = checkNotNull(repo.recover(DraftSlot.New))
                assertEquals(cleared, recovered)
                assertEquals(manualTime, recovered.payload.moment)
                assertNull(recovered.payload.place)
                assertTrue(recovered.payload.manualTime && recovered.payload.manualPlace)
                assertEquals(listOf(photoId), recovered.stamp.mediaIds)
                assertEquals(recovered, repo.applyDraftPhotoMetadata(recovered.stamp, photoId, photoTime, photoPlace))
                assertEquals(recovered, repo.recover(DraftSlot.New))
            } finally {
                database.close()
            }
        }

    @Test
    fun backdatingAcrossMonthBoundaryUpdatesDayCountsAndFeedPosition() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session = VaultSession(generation, key)
            try {
                val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(database)
                val feed = FeedRepository(database)
                val december = journalMoment("2026-12-01T15:00:00Z")
                val november = journalMoment("2026-11-30T15:00:00Z")

                suspend fun publish(
                    moment: EntryMoment,
                    body: String,
                ): PublishResult.Published {
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    return entries.publish(saved.stamp) as PublishResult.Published
                }
                val sentinel = publish(journalMoment("2026-12-01T14:00:00Z"), "Unchanged sentinel")
                val published = publish(december, "Moved across month")
                val before = feed.read(null).window
                assertEquals(2, before.days["2026-12-01"]?.entries)
                assertNull(before.days["2026-11-30"])
                assertEquals(listOf(published.entryId, sentinel.entryId), before.rows.map { it.id })

                val watching = CompletableDeferred<Unit>()
                val refreshed =
                    async {
                        withTimeout(5_000) {
                            feed.changes
                                .onEach { watching.complete(Unit) }
                                .dropWhile {
                                    feed.read(null).window.days["2026-11-30"] == null
                                }.first()
                            feed.read(null).window
                        }
                    }
                withTimeout(5_000) { watching.await() }

                val edit = checkNotNull(entries.begin(DraftSlot.Edit(published.entryId)))
                val backdated = checkNotNull(entries.applyPlacement(PlacementChange.Time(edit.stamp, november)))
                assertTrue(backdated.payload.manualTime)
                val saved = entries.publish(backdated.stamp) as PublishResult.Published
                assertEquals("2026-11-30", saved.localDay)

                val after = refreshed.await()
                assertEquals(1, after.days["2026-12-01"]?.entries)
                assertEquals(1, after.days["2026-11-30"]?.entries)
                assertEquals(listOf(sentinel.entryId, published.entryId), after.rows.map { it.id })
                assertEquals(before.rows.last(), after.rows.first())
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                key.fill(0)
            }
        }

    @Test
    fun migrationFromV2BackfillsManualFlagsAndAllowsLabelOnlyPlaces() =
        runBlocking {
            val dbName = "placement-migration-${UUID.randomUUID()}.db"
            migrations.createDatabase(dbName, 2).use { old ->
                old.execSQL(
                    """INSERT INTO entry
                   (id, body, occurred_ms, zone_id, offset_sec, local_day, minute, revision, created_ms, updated_ms)
                   VALUES ('manual-entry', 'Old manual', 0, 'UTC', 0, '1970-01-01', 0, 1, 0, 0)""",
                )
                old.execSQL(
                    """INSERT INTO entry
                   (id, body, occurred_ms, zone_id, offset_sec, local_day, minute, revision, created_ms, updated_ms)
                   VALUES ('photo-entry', 'Old photo', 0, 'UTC', 0, '1970-01-01', 1, 1, 0, 0)""",
                )
                old.execSQL(
                    """INSERT INTO entry_place (entry_id, lat_e7, lon_e7, label, source)
                   VALUES ('manual-entry', 100, 200, 'Station', 'manual')""",
                )
                old.execSQL(
                    """INSERT INTO entry_place (entry_id, lat_e7, lon_e7, label, source)
                   VALUES ('photo-entry', 300, 400, NULL, 'photo')""",
                )
            }
            val migrated = migrations.runMigrationsAndValidate(dbName, 3, true, PlacementMigration)
            migrated.close()

            val context = ApplicationProvider.getApplicationContext<Context>()
            val database =
                Room
                    .databaseBuilder(context, KladdeDatabase::class.java, dbName)
                    .addMigrations(PlacementMigration)
                    .build()
            try {
                val manual = checkNotNull(database.entryDao().getById("manual-entry"))
                val photo = checkNotNull(database.entryDao().getById("photo-entry"))
                assertTrue(manual.manualTime && manual.manualPlace)
                assertTrue(photo.manualTime)
                assertFalse(photo.manualPlace)
                assertEquals("Station", database.entryPlaceDao().getByEntryId("manual-entry")?.label)
                val labelOnly = EntryPlaceEntity("manual-entry", null, null, "Atrium", PlaceSource.MANUAL.code)
                database.entryPlaceDao().upsert(labelOnly)
                assertEquals(labelOnly, database.entryPlaceDao().getByEntryId("manual-entry"))
            } finally {
                database.close()
                context.deleteDatabase(dbName)
            }
        }

    private fun journalMoment(instant: String): EntryMoment = EntryMoment.fromInstant(Instant.parse(instant), ZoneId.of("America/New_York"))
}
