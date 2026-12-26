package com.kladde.app.events

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.DayLibraryCount
import com.kladde.app.gallery.DayLibraryPhotoRow
import com.kladde.app.gallery.DayPhotoPaging
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.gallery.rememberDayPhotoLane
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class DayCalendarPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val losAngeles = ZoneId.of("America/Los_Angeles")
    private val dayOne = LocalDate.of(2026, 10, 21)
    private val dayTwo = dayOne.plusDays(1)

    @Test
    fun calendarCoexistsWithLibraryPhotosHandlesOvernightMidnightAndDisappearingOpen() =
        runBlocking {
            withSyntheticMedia(
                listOf(Instant.parse("2026-10-21T03:00:00Z").toEpochMilli() to Color.rgb(42, 120, 200)),
            ) {
                withFixture { session, db ->
                    val entries = EntriesRepository(db)
                    val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T04:00:00Z"), kolkata)
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Sentinel journal post")))
                    entries.publish(saved.stamp) as PublishResult.Published

                    val calendarAccess = AtomicReference(SourceAccess.READY)
                    val photoAccess = AtomicReference(SourceAccess.PARTIAL)
                    val consent =
                        openConsent(
                            initialEnabled = setOf(JournalSource.CALENDAR, JournalSource.PHOTOS),
                            calendarAccess = calendarAccess,
                            photoAccess = photoAccess,
                        )
                    try {
                        val stub =
                            SyntheticCalendarProvider(
                                rows =
                                    mutableListOf(
                                        SyntheticEvent(
                                            calendarId = 7L,
                                            eventId = 101L,
                                            beginMs = Instant.parse("2026-10-21T00:00:00Z").toEpochMilli(),
                                            endMs = Instant.parse("2026-10-22T00:00:00Z").toEpochMilli(),
                                            allDay = true,
                                            title = "Offsite Holiday",
                                        ),
                                        SyntheticEvent(
                                            calendarId = 7L,
                                            eventId = 102L,
                                            // 22:30 IST on Oct 21 -> 01:30 IST on Oct 22
                                            beginMs = Instant.parse("2026-10-21T17:00:00Z").toEpochMilli(),
                                            endMs = Instant.parse("2026-10-21T20:00:00Z").toEpochMilli(),
                                            allDay = false,
                                            title = "Overnight Release Watch",
                                        ),
                                        SyntheticEvent(
                                            calendarId = 7L,
                                            eventId = 103L,
                                            // 23:00 IST -> 00:00 IST (exact local midnight on Oct 22)
                                            beginMs = Instant.parse("2026-10-21T17:30:00Z").toEpochMilli(),
                                            endMs = Instant.parse("2026-10-21T18:30:00Z").toEpochMilli(),
                                            allDay = false,
                                            title = "Ends At Midnight",
                                        ),
                                        SyntheticEvent(
                                            calendarId = 7L,
                                            eventId = 104L,
                                            beginMs = Instant.parse("2026-10-21T05:00:00Z").toEpochMilli(),
                                            endMs = Instant.parse("2026-10-21T06:00:00Z").toEpochMilli(),
                                            allDay = false,
                                            title = "Canceled Sync",
                                            canceled = true,
                                        ),
                                    ),
                            )
                        val provider = AndroidCalendarProvider(ContentResolver.wrap(stub))
                        val gallery = MediaStoreDayGallery(context, consent)
                        val repo = DayRepository(db, session)
                        val locale = context.resources.configuration.locales[0]
                        val clock = FeedClock(today = dayTwo, is24Hour = true, locale = locale, zone = kolkata)
                        var currentDate by mutableStateOf(dayOne)
                        val opened = AtomicReference<CalendarViewRequest?>(null)

                        compose.setContent {
                            val initial = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                            val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                            val sources = remember(initial.request) { DayTimelineLanes(initial) }
                            val photos = rememberDayPhotoLane(gallery, sources) { true }
                            val openCalendar =
                                rememberDayCalendarOpener(
                                    consent = consent,
                                    provider = provider,
                                    sources = sources,
                                    retry = 0,
                                    isCurrent = { true },
                                    selectedCalendars = remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                                    onOpenView = { opened.set(it) },
                                )
                            val timeline by sources.timeline.collectAsState()
                            KladdeTheme(reducedMotion = true) {
                                DayDetailScreen(
                                    timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                    failed = false,
                                    clock = clock,
                                    author = "Synthetic Owner",
                                    authorPortrait = null,
                                    media = db.media,
                                    useFahrenheit = false,
                                    onBack = {},
                                    onPreviousDay = { currentDate = dayOne },
                                    onNextDay = { currentDate = dayTwo },
                                    onAdd = {},
                                    onOpenEntry = {},
                                    onOpenPerson = {},
                                    onOpenTag = {},
                                    onOpenMood = { _, _ -> },
                                    onRetry = {},
                                    onOpenSource = openCalendar,
                                    libraryCount = { DayLibraryCount(photos) },
                                    libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
                                    libraryPaging = { DayPhotoPaging(photos, gallery) { true } },
                                )
                            }
                        }

                        val threeEvents = context.resources.getQuantityString(R.plurals.day_events, 3, 3)
                        val onePhoto = context.resources.getQuantityString(R.plurals.day_library_photo_count, 1, 1)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(threeEvents).fetchSemanticsNodes().isNotEmpty() &&
                                compose.onAllNodesWithText(onePhoto).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithText("Sentinel journal post").assertIsDisplayed()
                        compose.onNodeWithText("Offsite Holiday").assertIsDisplayed()
                        compose.onNodeWithText("Overnight Release Watch").assertIsDisplayed()
                        compose.onNodeWithText("Ends At Midnight").assertIsDisplayed()
                        assertTrue(compose.onAllNodesWithText("Canceled Sync").fetchSemanticsNodes().isEmpty())

                        // Tap calendar event -> read-only view request produced.
                        compose.onNodeWithText("Overnight Release Watch").performClick()
                        compose.waitUntil(5_000) { opened.get() != null }
                        assertEquals(102L, opened.get()?.eventId)

                        // Remove instance before tapping again -> disappearing instance handled safely.
                        opened.set(null)
                        stub.rows.removeAll { it.eventId == 102L }
                        compose.onNodeWithText("Overnight Release Watch").performClick()
                        compose.waitForIdle()
                        assertEquals(null, opened.get())

                        // Restore overnight event and switch to dayTwo: overnight stays, midnight-ending omitted.
                        stub.rows +=
                            SyntheticEvent(
                                calendarId = 7L,
                                eventId = 102L,
                                beginMs = Instant.parse("2026-10-21T17:00:00Z").toEpochMilli(),
                                endMs = Instant.parse("2026-10-21T20:00:00Z").toEpochMilli(),
                                allDay = false,
                                title = "Overnight Release Watch",
                            )
                        compose.runOnUiThread { currentDate = dayTwo }
                        val oneEvent = context.resources.getQuantityString(R.plurals.day_events, 1, 1)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(oneEvent).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithText("Overnight Release Watch").assertIsDisplayed()
                        assertTrue(compose.onAllNodesWithText("Ends At Midnight").fetchSemanticsNodes().isEmpty())
                        assertTrue(compose.onAllNodesWithText("Offsite Holiday").fetchSemanticsNodes().isEmpty())

                        // Disable calendar while viewing dayOne -> events vanish, journal post & library photo remain.
                        compose.runOnUiThread { currentDate = dayOne }
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(threeEvents).fetchSemanticsNodes().isNotEmpty()
                        }
                        assertTrue(consent.setEnabled(JournalSource.CALENDAR, false))
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText("Offsite Holiday").fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodesWithText(threeEvents).fetchSemanticsNodes().isEmpty()
                        }
                        compose.onNodeWithText("Sentinel journal post").assertIsDisplayed()
                        compose.onNodeWithText(onePhoto).assertIsDisplayed()
                    } finally {
                        consent.close()
                    }
                }
            }
        }

    @Test
    fun revokedPermissionCanceledInFlightReadAndDstNegativeOffsetHoldOnApi37() =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                // 2026-11-01 is 25h DST fall-back day in America/Los_Angeles.
                val fallBackDay = LocalDate.of(2026, 11, 1)
                val moment = EntryMoment.fromInstant(Instant.parse("2026-11-01T18:00:00Z"), losAngeles)
                val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "DST Sentinel Post")))
                entries.publish(saved.stamp) as PublishResult.Published

                val calendarAccess = AtomicReference(SourceAccess.READY)
                val consent =
                    openConsent(
                        initialEnabled = setOf(JournalSource.CALENDAR),
                        calendarAccess = calendarAccess,
                    )
                try {
                    val queryStarted = CountDownLatch(1)
                    val canceledObserved = AtomicBoolean(false)
                    val blockFirstQuery = AtomicBoolean(false)
                    val stub =
                        SyntheticCalendarProvider(
                            rows =
                                mutableListOf(
                                    SyntheticEvent(
                                        calendarId = 7L,
                                        eventId = 201L,
                                        beginMs = Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(),
                                        endMs = Instant.parse("2026-11-02T00:00:00Z").toEpochMilli(),
                                        allDay = true,
                                        title = "DST All Day UTC",
                                    ),
                                    SyntheticEvent(
                                        calendarId = 7L,
                                        eventId = 202L,
                                        beginMs = Instant.parse("2026-11-01T09:15:00Z").toEpochMilli(),
                                        endMs = Instant.parse("2026-11-01T09:45:00Z").toEpochMilli(),
                                        allDay = false,
                                        title = "Repeated Hour Meeting",
                                    ),
                                ),
                            onInstancesQuery = { signal ->
                                if (blockFirstQuery.compareAndSet(true, false)) {
                                    queryStarted.countDown()
                                    val canceledLatch = CountDownLatch(1)
                                    signal?.setOnCancelListener {
                                        canceledObserved.set(true)
                                        canceledLatch.countDown()
                                    }
                                    canceledLatch.await(5, TimeUnit.SECONDS)
                                    if (signal?.isCanceled == true) throw OperationCanceledException()
                                }
                            },
                        )
                    val provider = AndroidCalendarProvider(ContentResolver.wrap(stub))
                    val repo = DayRepository(db, session)
                    val locale = context.resources.configuration.locales[0]
                    val clock = FeedClock(today = fallBackDay.plusDays(1), is24Hour = false, locale = locale, zone = losAngeles)
                    var currentDate by mutableStateOf(fallBackDay)
                    var retry by mutableStateOf(0)

                    compose.setContent {
                        val initial = remember(currentDate) { DayTimeline.open(currentDate, losAngeles) }
                        val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                        val sources = remember(initial.request) { DayTimelineLanes(initial) }
                        val openCalendar =
                            rememberDayCalendarOpener(
                                consent = consent,
                                provider = provider,
                                sources = sources,
                                retry = retry,
                                isCurrent = { true },
                                selectedCalendars = remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                                onOpenView = {},
                            )
                        val timeline by sources.timeline.collectAsState()
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                            KladdeTheme(darkTheme = true, reducedMotion = true) {
                                Box(Modifier.width(360.dp).height(640.dp)) {
                                    DayDetailScreen(
                                        timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                        failed = false,
                                        clock = clock,
                                        author = "Synthetic Owner",
                                        authorPortrait = null,
                                        media = db.media,
                                        useFahrenheit = false,
                                        onBack = {},
                                        onPreviousDay = {},
                                        onNextDay = {},
                                        onAdd = {},
                                        onOpenEntry = {},
                                        onOpenPerson = {},
                                        onOpenTag = {},
                                        onOpenMood = { _, _ -> },
                                        onRetry = { retry++ },
                                        onOpenSource = openCalendar,
                                    )
                                }
                            }
                        }
                    }

                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText("DST All Day UTC").fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText("Repeated Hour Meeting").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("DST Sentinel Post").assertIsDisplayed()

                    // Trigger a blocked read, then revoke permission mid-flight -> CancellationSignal cancels read, Denied shown, post stays.
                    blockFirstQuery.set(true)
                    compose.runOnUiThread { retry++ }
                    compose.waitUntil(5_000) { queryStarted.count == 0L }
                    calendarAccess.set(SourceAccess.UNAVAILABLE)
                    consent.refresh()

                    val deniedText = context.getString(R.string.day_source_denied, context.getString(R.string.day_source_calendar))
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(deniedText).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText("DST All Day UTC").fetchSemanticsNodes().isEmpty()
                    }
                    assertTrue("Expected CancellationSignal cancellation on mid-flight revoke", canceledObserved.get())
                    compose.onNodeWithText("DST Sentinel Post").assertIsDisplayed()
                } finally {
                    consent.close()
                }
            }
        }

    @Test
    fun realSystemCalendarProviderQueryWithPermissionMatchesPlatformContract() =
        runBlocking {
            // Exercises the real Android CalendarContract provider on API 37 (read-only).
            val provider = AndroidCalendarProvider(context.contentResolver)
            val hasPermission =
                context.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            if (hasPermission) {
                val calendars = provider.visibleCalendars()
                assertNotNull("Granted READ_CALENDAR should query real CalendarContract without failure", calendars)
            } else {
                var threwSecurity = false
                try {
                    provider.visibleCalendars()
                } catch (_: SecurityException) {
                    threwSecurity = true
                }
                assertTrue("Without READ_CALENDAR, real CalendarContract must reject with SecurityException", threwSecurity)
            }
        }

    @Test
    fun measureCalendarDaySwitchFeedbackWithin500Ms() =
        runBlocking {
            withFixture { session, db ->
                val consent = openConsent(initialEnabled = setOf(JournalSource.CALENDAR))
                try {
                    val stub =
                        SyntheticCalendarProvider(
                            rows =
                                mutableListOf(
                                    SyntheticEvent(
                                        calendarId = 7L,
                                        eventId = 301L,
                                        beginMs = Instant.parse("2026-10-21T03:00:00Z").toEpochMilli(),
                                        endMs = Instant.parse("2026-10-21T04:00:00Z").toEpochMilli(),
                                        allDay = false,
                                        title = "Morning Brief",
                                    ),
                                    SyntheticEvent(
                                        calendarId = 7L,
                                        eventId = 302L,
                                        beginMs = Instant.parse("2026-10-21T06:00:00Z").toEpochMilli(),
                                        endMs = Instant.parse("2026-10-21T07:00:00Z").toEpochMilli(),
                                        allDay = false,
                                        title = "Design Review",
                                    ),
                                    SyntheticEvent(
                                        calendarId = 7L,
                                        eventId = 303L,
                                        beginMs = Instant.parse("2026-10-22T05:00:00Z").toEpochMilli(),
                                        endMs = Instant.parse("2026-10-22T06:00:00Z").toEpochMilli(),
                                        allDay = false,
                                        title = "Next Day Sync",
                                    ),
                                ),
                        )
                    val provider = AndroidCalendarProvider(ContentResolver.wrap(stub))
                    val repo = DayRepository(db, session)
                    val locale = context.resources.configuration.locales[0]
                    val clock = FeedClock(today = dayTwo, is24Hour = true, locale = locale, zone = kolkata)
                    var currentDate by mutableStateOf(dayOne)

                    compose.setContent {
                        val initial = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                        val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                        val sources = remember(initial.request) { DayTimelineLanes(initial) }
                        val openCalendar =
                            rememberDayCalendarOpener(
                                consent = consent,
                                provider = provider,
                                sources = sources,
                                retry = 0,
                                isCurrent = { true },
                                selectedCalendars = remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                                onOpenView = {},
                            )
                        val timeline by sources.timeline.collectAsState()
                        KladdeTheme(reducedMotion = true) {
                            DayDetailScreen(
                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                failed = false,
                                clock = clock,
                                author = "Synthetic Owner",
                                authorPortrait = null,
                                media = db.media,
                                useFahrenheit = false,
                                onBack = {},
                                onPreviousDay = { currentDate = dayOne },
                                onNextDay = { currentDate = dayTwo },
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                                onOpenSource = openCalendar,
                            )
                        }
                    }

                    val twoEvents = context.resources.getQuantityString(R.plurals.day_events, 2, 2)
                    val oneEvent = context.resources.getQuantityString(R.plurals.day_events, 1, 1)
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(twoEvents).fetchSemanticsNodes().isNotEmpty()
                    }

                    val samplesMs = mutableListOf<Long>()
                    repeat(10) { i ->
                        val target = if (i % 2 == 0) dayTwo else dayOne
                        val expected = if (i % 2 == 0) oneEvent else twoEvents
                        val startNs = System.nanoTime()
                        compose.runOnUiThread { currentDate = target }
                        compose.waitUntil(5_000) {
                            compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
                        }
                        samplesMs += (System.nanoTime() - startNs) / 1_000_000L
                    }
                    val sorted = samplesMs.sorted()
                    val median = sorted[sorted.size / 2]
                    val max = sorted.last()
                    Log.i("K29Perf", "calendar_day_switch_samples_ms=$samplesMs median_ms=$median max_ms=$max")
                    assertTrue("Expected median calendar day switch <= 500 ms, got ${median}ms ($samplesMs)", median <= 500L)
                } finally {
                    consent.close()
                }
            }
        }

    private suspend fun openConsent(
        initialEnabled: Set<JournalSource>,
        calendarAccess: AtomicReference<SourceAccess> = AtomicReference(SourceAccess.READY),
        photoAccess: AtomicReference<SourceAccess> = AtomicReference(SourceAccess.DISABLED),
    ): SourceConsentGate {
        val enabledSources = initialEnabled.toMutableSet()
        val store =
            object : SourceConsentStore {
                override suspend fun enabled(): Set<JournalSource> = enabledSources.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) enabledSources.add(source) else enabledSources.remove(source)
                }
            }
        return SourceConsentGate
            .open(store) { source ->
                when (source) {
                    JournalSource.CALENDAR -> calendarAccess.get()
                    JournalSource.PHOTOS -> photoAccess.get()
                    else -> SourceAccess.DISABLED
                }
            }.apply { setForeground(true) }
    }

    private suspend fun withSyntheticMedia(
        specs: List<Pair<Long, Int>>,
        block: suspend (List<Uri>) -> Unit,
    ) {
        val resolver = context.contentResolver
        val inserted = mutableListOf<Uri>()
        val exifTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
        try {
            specs.forEachIndexed { idx, (takenMs, color) ->
                val zoned = Instant.ofEpochMilli(takenMs).atZone(kolkata)
                val temp = File.createTempFile("kladde-k29-syn-$idx-", ".jpg", context.cacheDir)
                val jpegBytes =
                    try {
                        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                        try {
                            temp.outputStream().use { out -> check(bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)) }
                        } finally {
                            bmp.recycle()
                        }
                        ExifInterface(temp).apply {
                            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifTimeFormatter.format(zoned))
                            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, zoned.offset.id)
                            saveAttributes()
                        }
                        temp.readBytes()
                    } finally {
                        temp.delete()
                    }
                val values =
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "kladde_k29_syn_${UUID.randomUUID()}_$idx.jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/KladdeSynthetic")
                        put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                inserted += uri
                checkNotNull(resolver.openOutputStream(uri)).use { out -> out.write(jpegBytes) }
                resolver.update(
                    uri,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                        put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
                    },
                    null,
                    null,
                )
            }
            block(inserted)
        } finally {
            inserted.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
        }
    }

    private suspend fun withFixture(block: suspend (VaultSession, KladdeDatabase) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        try {
            val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
            block(session, db)
        } finally {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }

    private data class SyntheticEvent(
        val calendarId: Long,
        val eventId: Long,
        val beginMs: Long,
        val endMs: Long,
        val allDay: Boolean,
        val title: String,
        val canceled: Boolean = false,
    )

    private class SyntheticCalendarProvider(
        val rows: MutableList<SyntheticEvent>,
        val onInstancesQuery: (CancellationSignal?) -> Unit = {},
    ) : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
            cancellationSignal: CancellationSignal?,
        ): Cursor {
            val columns = projection.orEmpty().toList()
            if (uri == Calendars.CONTENT_URI) {
                val values =
                    mapOf(
                        Calendars._ID to 7L,
                        Calendars.CALENDAR_DISPLAY_NAME to "Synthetic Calendar",
                    )
                return MatrixCursor(columns.toTypedArray()).apply { addRow(columns.map(values::get)) }
            }
            onInstancesQuery(cancellationSignal)
            val segments = uri.pathSegments
            val rangeStart = segments[segments.lastIndex - 1].toLong()
            val rangeEnd = segments.last().toLong()
            val matched = rows.filter { it.beginMs < rangeEnd && it.endMs > rangeStart }
            return MatrixCursor(columns.toTypedArray()).apply {
                for (event in matched) {
                    val values: Map<String, Any?> =
                        mapOf(
                            Events.CALENDAR_ID to event.calendarId,
                            Instances.EVENT_ID to event.eventId,
                            Instances.BEGIN to event.beginMs,
                            Instances.END to event.endMs,
                            Events.ALL_DAY to if (event.allDay) 1 else 0,
                            Events.TITLE to event.title,
                            Events.STATUS to if (event.canceled) Events.STATUS_CANCELED else Events.STATUS_CONFIRMED,
                            Events.DELETED to 0,
                            Events.ORIGINAL_ID to null,
                            Events.ORIGINAL_INSTANCE_TIME to null,
                        )
                    addRow(columns.map(values::get))
                }
            }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = query(uri, projection, selection, selectionArgs, sortOrder, null)

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = error("Unexpected calendar write")

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = error("Unexpected calendar write")

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = error("Unexpected calendar write")
    }
}
