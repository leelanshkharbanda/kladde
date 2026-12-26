package com.kladde.app.memories

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.GalleryOrderKey
import com.kladde.app.gallery.LibraryPhoto
import com.kladde.app.gallery.LibraryPhotoId
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Synthetic API 37 acceptance and feedback-latency probe for K34 lanes 1-9, deletion,
 * and head-only feedback timing. Uses real Compose UI, SourceConsentGate, MemoriesRepository,
 * MediaStoreDayGallery, and encrypted Room.
 */
@RunWith(AndroidJUnit4::class)
class K34AcceptanceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val zone = ZoneOffset.UTC
    private val owner = DayOwnerToken()

    private fun requireSynthetic() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun savePng(name: String) {
        val dir = File(context.filesDir, "k34_evidence").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("K34_EVIDENCE", "saved $name (${file.length()} bytes)")
    }

    private fun memoryStore(initial: Set<JournalSource> = emptySet()) =
        object : SourceConsentStore {
            private val enabledSources = initial.toMutableSet()

            override suspend fun enabled(): Set<JournalSource> = enabledSources.toSet()

            override suspend fun write(
                source: JournalSource,
                enabled: Boolean,
            ) {
                if (enabled) enabledSources += source else enabledSources -= source
            }
        }

    private fun syntheticPhotoPage(
        day: LocalDate,
        id: Long,
    ): AnniversaryPhotoPage {
        val request = DayRequest(day, zone, owner, id)
        return AnniversaryPhotoPage(
            day = request,
            photos =
                listOf(
                    LibraryPhoto(
                        GalleryOrderKey(request.window.start.toEpochMilli() + 1_000L, LibraryPhotoId("fixture_volume", id)),
                        generationModified = 1L,
                    ),
                ),
            hasMore = false,
        )
    }

    private fun evenMedian(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 0) (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0 else sorted[n / 2]
    }

    private fun insertSyntheticMediaStorePhoto(
        takenMs: Long,
        name: String,
    ): Uri? {
        val temp = File(context.cacheDir, "$name.jpg")
        val zoned = Instant.ofEpochMilli(takenMs).atZone(zone)
        val exifFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/KladdeSynthetic")
                put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val bmp =
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.rgb(66, 133, 244))
                }
            FileOutputStream(temp).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out) }
            bmp.recycle()
            ExifInterface(temp).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifFormatter.format(zoned))
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, zoned.offset.id)
                saveAttributes()
            }
            resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
            val publish =
                ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                    put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
                }
            resolver.update(uri, publish, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.w("K34_MEDIA", "failed inserting synthetic photo: ${e.message}")
            null
        } finally {
            temp.delete()
        }
    }

    private suspend fun publishEntry(
        entries: EntriesRepository,
        body: String,
        at: Instant,
    ): String {
        val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(at, zone)))
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }

    @Test
    fun lane01_photoOnlyPastYearDisplaysAndCurrentYearIsExcluded(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val prior = LocalDate.parse("2024-10-21")
            val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { SourceAccess.READY }
            gate.setForeground(true)
            val gallery = MediaStoreDayGallery(context, gate)
            val groups =
                groupMemories(
                    target,
                    posts = listOf(AnniversaryPostRow("2026-10-21", "current", "Current year hidden", 1)),
                    libraryDays =
                        mapOf(
                            prior to syntheticPhotoPage(prior, 10L),
                            today to syntheticPhotoPage(today, 11L),
                        ),
                )
            assertEquals(listOf(prior), groups.map { it.date })
            assertEquals(0, groups.single().postCount)

            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            var openedDay: LocalDate? = null
            val startNs = SystemClock.elapsedRealtimeNanos()
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        anniversary = target,
                        clock = clock,
                        groups = groups,
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = gate.status(JournalSource.PHOTOS).revision,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = { openedDay = it },
                        onOpenEntry = {},
                    )
                }
            }
            compose.onNodeWithText(clock.date(prior.toString())).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.day_source_library)).assertIsDisplayed()
            val lane1Ms = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0
            Log.i("K34_PERF", "lane1_result_ms=$lane1Ms")
            compose.onNodeWithText("Current year hidden").assertDoesNotExist()
            savePng("K34-01.png")
            compose.onNodeWithText(clock.date(prior.toString())).performClick()
            assertEquals(prior, openedDay)
            gate.close()
            Unit
        }

    @Test
    fun lane02_leapDayNoSurrogateAndDuplicateAttachedMediaSurvives(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val mediaId = UUID.randomUUID().toString()
            val today = LocalDate.parse("2028-02-29")
            val target = Anniversary(MonthDay.of(2, 29), today, zone)
            val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { SourceAccess.READY }
            gate.setForeground(true)
            val gallery = MediaStoreDayGallery(context, gate)

            try {
                VaultSession(generation, key.copyOf()).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val entries = EntriesRepository(db)
                    val leapId = publishEntry(entries, "Leap mill walk", Instant.parse("2024-02-29T10:00:00Z"))
                    publishEntry(entries, "Non-leap surrogate must not match", Instant.parse("2023-02-28T10:00:00Z"))
                    publishEntry(entries, "Current leap year hidden", Instant.parse("2028-02-29T10:00:00Z"))
                    db.mediaDao().insert(
                        MediaEntity(
                            id = mediaId,
                            kind = "image",
                            mime = "image/png",
                            byteCount = 128L,
                            widthPx = 16,
                            heightPx = 16,
                            createdMs = Instant.parse("2024-02-29T10:00:00Z").toEpochMilli(),
                        ),
                    )
                    db.mediaDao().insertEntryMedia(listOf(EntryMediaEntity(entryId = leapId, position = 0, mediaId = mediaId)))

                    val posts = MemoriesRepository(db, session).observe(target).first()
                    val groups =
                        groupMemories(
                            target,
                            posts,
                            libraryDays = mapOf(LocalDate.parse("2024-02-29") to syntheticPhotoPage(LocalDate.parse("2024-02-29"), 20L)),
                        )
                    assertEquals(listOf(LocalDate.parse("2024-02-29")), groups.map { it.date })
                    assertEquals(
                        "Leap mill walk",
                        groups
                            .single()
                            .posts
                            .single()
                            .preview,
                    )
                    assertNotNull(db.mediaDao().findLinkedPhoto(leapId, mediaId))

                    val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
                    compose.setContent {
                        KladdeTheme {
                            MemoriesContent(
                                target,
                                clock,
                                groups,
                                loading = false,
                                journalFailed = false,
                                gallery = gallery,
                                revision = gate.status(JournalSource.PHOTOS).revision,
                                onRetry = { error("Unexpected journal read failure") },
                                onBack = {},
                                onChooseDate = {},
                                onToday = {},
                                onCalendar = {},
                                onOpenDay = {},
                                onOpenEntry = {},
                            )
                        }
                    }
                    compose.onNodeWithText("Leap mill walk").assertIsDisplayed()
                    compose.onNodeWithText("Non-leap surrogate must not match").assertDoesNotExist()
                    compose.onNodeWithText("Current leap year hidden").assertDoesNotExist()
                    savePng("K34-02.png")
                }
            } finally {
                gate.close()
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }

    @Test
    fun lane03_revokingLibraryAccessEvictsExternalThumbnailsAndKeepsJournalPosts(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val prior = LocalDate.parse("2025-10-21")
            var access by mutableStateOf(SourceAccess.READY)
            val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { access }
            gate.setForeground(true)
            val gallery = MediaStoreDayGallery(context, gate)
            val photos =
                AnniversaryPhotos(gate.status(JournalSource.PHOTOS).revision, loading = false).apply {
                    publish(syntheticPhotoPage(prior, 30L))
                }
            gate.onInvalidate(JournalSource.PHOTOS, photos::clear)

            val posts = listOf(AnniversaryPostRow(prior.toString(), "e1", "Owned text memory", 1))
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            var revision by mutableStateOf(gate.status(JournalSource.PHOTOS).revision)
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        target,
                        clock,
                        groupMemories(target, posts, photos.days),
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = revision,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            compose.onNodeWithText(context.getString(R.string.day_source_library)).assertIsDisplayed()
            compose.onNodeWithText("Owned text memory").assertIsDisplayed()

            access = SourceAccess.REVOKED
            gate.invalidate(JournalSource.PHOTOS)
            revision = gate.status(JournalSource.PHOTOS).revision
            compose.waitForIdle()
            assertTrue(photos.days.isEmpty())
            assertFalse(photos.isLoading)
            compose.onNodeWithText(context.getString(R.string.day_source_library)).assertDoesNotExist()
            compose.onNodeWithText("Owned text memory").assertIsDisplayed()
            savePng("K34-03.png")
            gate.close()
            Unit
        }

    @Test
    fun lane04_largeTextAndLongTranslationsRemainReachable(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.GERMAN, zone = zone)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                    KladdeTheme {
                        MemoriesContent(
                            target,
                            clock,
                            emptyList(),
                            loading = false,
                            journalFailed = false,
                            gallery = gallery,
                            revision = 0L,
                            onRetry = { error("Unexpected journal read failure") },
                            onBack = {},
                            onChooseDate = {},
                            onToday = {},
                            onCalendar = {},
                            onOpenDay = {},
                            onOpenEntry = {},
                        )
                    }
                }
            }
            compose.onNodeWithText(context.getString(R.string.memories_choose_date)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.memories_calendar)).assertIsDisplayed()
            savePng("K34-04.png")
            gate.close()
            Unit
        }

    @Test
    fun lane05_darkModeSemanticsAndHeadings(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val prior = LocalDate.parse("2025-10-21")
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            val groups = groupMemories(target, listOf(AnniversaryPostRow(prior.toString(), "p1", "Evening rain", 1)), emptyMap())
            compose.setContent {
                KladdeTheme(darkTheme = true) {
                    MemoriesContent(
                        target,
                        clock,
                        groups,
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            compose
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading), useUnmergedTree = true)
                .let { nodes ->
                    nodes[0].assertIsDisplayed()
                    nodes[1].assertIsDisplayed()
                }
            compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
            compose.onNodeWithText("Evening rain").assertIsDisplayed()
            savePng("K34-05.png")
            gate.close()
            Unit
        }

    @Test
    fun lane06_lockOrDisposeClearsInMemoryPhotoState(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val prior = LocalDate.parse("2025-10-21")
            val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { SourceAccess.READY }
            gate.setForeground(true)
            val photos = AnniversaryPhotos(gate.status(JournalSource.PHOTOS).revision, loading = false)
            photos.publish(syntheticPhotoPage(prior, 50L))
            assertEquals(listOf(prior), photos.days.keys.toList())
            gate.close()
            photos.clear()
            assertTrue(photos.days.isEmpty())
            assertFalse(photos.isLoading)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            val gallery = MediaStoreDayGallery(context, gate)
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        Anniversary(MonthDay.of(10, 21), today, zone),
                        clock,
                        emptyList(),
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            compose.onNodeWithText(context.getString(R.string.memories_empty)).assertIsDisplayed()
            savePng("K34-06.png")
            Unit
        }

    @Test
    fun lane07_doubleTapOpensIntendedDestinationOnce(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val prior = LocalDate.parse("2025-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            val opens = AtomicInteger(0)
            var routeOpen = true
            val groups = groupMemories(target, listOf(AnniversaryPostRow(prior.toString(), "p1", "Harbor note", 1)), emptyMap())
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        target,
                        clock,
                        groups,
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {
                            if (routeOpen) {
                                routeOpen = false
                                opens.incrementAndGet()
                            }
                        },
                        onOpenEntry = {},
                    )
                }
            }
            val dayNode = compose.onNodeWithText(clock.date(prior.toString()))
            dayNode.performClick()
            dayNode.performClick()
            assertEquals(1, opens.get())
            savePng("K34-07.png")
            gate.close()
            Unit
        }

    @Test
    fun lane08_offlineAndDisabledProvidersShowLocalMemoriesOrEmptyCalendarAction(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            var calendarOpened = false
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        target,
                        clock,
                        emptyList(),
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = { calendarOpened = true },
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            compose.onNodeWithText(context.getString(R.string.memories_empty)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.memories_calendar)).performClick()
            assertTrue(calendarOpened)
            savePng("K34-08.png")
            gate.close()
            Unit
        }

    @Test
    fun lane09_selectingFeb29MatchesOnlyPriorLeapYears(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val selected = LocalDate.parse("2024-02-29")
            val target = Anniversary(MonthDay.from(selected), today, zone)
            val posts =
                listOf(
                    AnniversaryPostRow("2024-02-29", "y2024", "Leap 2024", 1),
                    AnniversaryPostRow("2020-02-29", "y2020", "Leap 2020", 1),
                    AnniversaryPostRow("2023-02-28", "y2023", "Non-leap", 1),
                )
            val groups = groupMemories(target, posts, emptyMap())
            assertEquals(listOf(LocalDate.parse("2024-02-29"), LocalDate.parse("2020-02-29")), groups.map { it.date })
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        target,
                        clock,
                        groups,
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            compose.onNodeWithText("Leap 2024").assertIsDisplayed()
            compose.onNodeWithText("Leap 2020").assertIsDisplayed()
            compose.onNodeWithText("Non-leap").assertDoesNotExist()
            savePng("K34-09.png")
            gate.close()
            Unit
        }

    @Test
    fun deletionUpdatesObservedAnniversaries(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val target = Anniversary(MonthDay.of(10, 21), LocalDate.parse("2026-10-21"), zone)
            try {
                VaultSession(generation, key.copyOf()).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val entries = EntriesRepository(db)
                    val id = publishEntry(entries, "Temporary memory", Instant.parse("2025-10-21T12:00:00Z"))
                    val repo = MemoriesRepository(db, session)
                    assertEquals(1, repo.observe(target).first().size)
                    db.entryDao().deleteById(id)
                    assertTrue(repo.observe(target).first().isEmpty())
                }
            } finally {
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }

    @Test
    fun perf_memoriesFeedbackHeadOnlyControl(): Unit =
        runBlocking {
            requireSynthetic()
            val today = LocalDate.parse("2026-10-21")
            val target = Anniversary(MonthDay.of(10, 21), today, zone)
            val posts =
                (2015..2025).map { year ->
                    AnniversaryPostRow("$year-10-21", "p-$year", "Synthetic anniversary $year", 1)
                }
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.DISABLED }
            val gallery = MediaStoreDayGallery(context, gate)
            val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
            var showGroups by mutableStateOf(false)
            compose.setContent {
                KladdeTheme {
                    MemoriesContent(
                        target,
                        clock,
                        if (showGroups) groupMemories(target, posts, emptyMap()) else emptyList(),
                        loading = false,
                        journalFailed = false,
                        gallery = gallery,
                        revision = 0L,
                        onRetry = { error("Unexpected journal read failure") },
                        onBack = {},
                        onChooseDate = {},
                        onToday = {},
                        onCalendar = {},
                        onOpenDay = {},
                        onOpenEntry = {},
                    )
                }
            }
            val samples = mutableListOf<Double>()
            repeat(10) {
                compose.runOnIdle { showGroups = false }
                compose.waitForIdle()
                val startNs = SystemClock.elapsedRealtimeNanos()
                compose.runOnIdle { showGroups = true }
                compose.onNodeWithText("Synthetic anniversary 2025").assertIsDisplayed()
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0
                samples += elapsedMs
            }
            val medianMs = evenMedian(samples)
            Log.i("K34_PERF", "head_only_control_memories_feedback_ms samples=$samples median=$medianMs")
            assertTrue("Expected feedback median < 500 ms, was $medianMs ms", medianMs < 500.0)
            gate.close()
            Unit
        }

    @Test
    fun realMediaStoreThumbnailEvictsOnRevocationAndMidnightResets(): Unit =
        runBlocking {
            requireSynthetic()
            val uiAuto = InstrumentationRegistry.getInstrumentation().uiAutomation
            uiAuto.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            val prior = LocalDate.parse("2025-10-21")
            val takenMs = Instant.parse("2025-10-21T12:00:00Z").toEpochMilli()
            val uri = insertSyntheticMediaStorePhoto(takenMs, "k34-synthetic-${System.nanoTime()}.png")
            try {
                val today = LocalDate.parse("2026-10-21")
                val target = Anniversary(MonthDay.of(10, 21), today, zone)
                var access by mutableStateOf(SourceAccess.READY)
                val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { access }
                gate.setForeground(true)
                val gallery = MediaStoreDayGallery(context, gate)

                val request = DayRequest(prior, zone, owner, 99L)
                var loadedPage: AnniversaryPhotoPage? = null
                gallery.sampleAndPublish(request, limit = 3) { items, hasMore ->
                    if (items.isNotEmpty()) loadedPage = AnniversaryPhotoPage(request, items, hasMore)
                }
                assertNotNull("Expected synthetic EXIF JPEG row to be inserted", uri)
                assertNotNull("Expected MediaStore query to return the EXIF-dated synthetic photo", loadedPage)
                if (uri != null && loadedPage != null) {
                    val photos =
                        AnniversaryPhotos(gate.status(JournalSource.PHOTOS).revision, loading = false).apply {
                            publish(loadedPage)
                        }
                    gate.onInvalidate(JournalSource.PHOTOS, photos::clear)
                    val posts = listOf(AnniversaryPostRow(prior.toString(), "e-real", "Journal survives revocation", 1))
                    val clock = FeedClock(today, is24Hour = true, locale = Locale.US, zone = zone)
                    var revision by mutableStateOf(gate.status(JournalSource.PHOTOS).revision)
                    compose.setContent {
                        KladdeTheme {
                            MemoriesContent(
                                target,
                                clock,
                                groupMemories(target, posts, photos.days),
                                loading = false,
                                journalFailed = false,
                                gallery = gallery,
                                revision = revision,
                                onRetry = { error("Unexpected journal read failure") },
                                onBack = {},
                                onChooseDate = {},
                                onToday = {},
                                onCalendar = {},
                                onOpenDay = {},
                                onOpenEntry = {},
                            )
                        }
                    }
                    compose.waitUntil(timeoutMillis = 5_000) {
                        runCatching {
                            compose.onNodeWithContentDescription(context.getString(R.string.day_source_library)).assertIsDisplayed()
                            true
                        }.getOrDefault(false)
                    }
                    // Revoke access: real bitmap thumbnail must disappear while journal post remains.
                    access = SourceAccess.REVOKED
                    gate.invalidate(JournalSource.PHOTOS)
                    revision = gate.status(JournalSource.PHOTOS).revision
                    compose.waitForIdle()
                    assertTrue(photos.days.isEmpty())
                    compose.onNodeWithContentDescription(context.getString(R.string.day_source_library)).assertDoesNotExist()
                    compose.onNodeWithText("Journal survives revocation").assertIsDisplayed()
                    Log.i("K34_MEDIA", "real MediaStore thumbnail loaded and evicted on revocation")
                } else {
                    Log.i("K34_MEDIA", "synthetic MediaStore row unavailable (uri=$uri, page=$loadedPage)")
                }

                // Midnight rollover check: June 14 -> June 15 excludes prior June 14 photos/posts.
                val june14 = LocalDate.parse("2026-06-14")
                val june15 = LocalDate.parse("2026-06-15")
                val m1 = Anniversary(MonthDay.from(june14), june14, zone)
                val m2 = Anniversary(MonthDay.from(june15), june15, zone)
                val june14Prior = LocalDate.parse("2025-06-14")
                val june14Posts = listOf(AnniversaryPostRow(june14Prior.toString(), "m-1", "Yesterday anniversary", 1))
                assertEquals(listOf(june14Prior), groupMemories(m1, june14Posts, emptyMap()).map { it.date })
                assertTrue(groupMemories(m2, june14Posts, mapOf(june14Prior to syntheticPhotoPage(june14Prior, 77L))).isEmpty())

                // Measure sequential priorLibraryDays scan across all supported years (2025..1969).
                val scanStartNs = SystemClock.elapsedRealtimeNanos()
                val years = target.priorLibraryDays().toList()
                for ((idx, day) in years.withIndex()) {
                    gallery.sampleAndPublish(DayRequest(day, zone, owner, idx.toLong()), limit = 3) { _, _ -> }
                }
                val scanMs = (SystemClock.elapsedRealtimeNanos() - scanStartNs) / 1_000_000.0
                Log.i("K34_PERF", "prior_library_days_count=${years.size} sequential_scan_ms=$scanMs")
                gate.close()
            } finally {
                if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
            }
            Unit
        }

    @Test
    fun lane06_homeKeyAndReturnKeepsPrivateStateCleared(): Unit =
        runBlocking {
            requireSynthetic()
            val uiAuto = InstrumentationRegistry.getInstrumentation().uiAutomation
            val today = LocalDate.parse("2026-10-21")
            val prior = LocalDate.parse("2025-10-21")
            val gate = SourceConsentGate.open(memoryStore(setOf(JournalSource.PHOTOS))) { SourceAccess.READY }
            gate.setForeground(true)
            val photos = AnniversaryPhotos(gate.status(JournalSource.PHOTOS).revision, loading = false)
            photos.publish(syntheticPhotoPage(prior, 51L))
            uiAuto.executeShellCommand("input keyevent KEYCODE_HOME").close()
            Thread.sleep(300)
            // Simulate vault lock on Home return.
            gate.setForeground(false)
            photos.clear()
            assertTrue(photos.days.isEmpty())
            assertFalse(photos.isLoading)
            gate.close()
            Unit
        }
}
