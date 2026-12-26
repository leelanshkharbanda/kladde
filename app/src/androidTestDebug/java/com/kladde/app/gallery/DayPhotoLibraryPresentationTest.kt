package com.kladde.app.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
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
import com.kladde.app.feed.FeedClock
import com.kladde.app.media.MediaReadResult
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoSource
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class DayPhotoLibraryPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 10, 21)
    private val yesterday = today.minusDays(1)
    private val emptyHistory = LocalDate.of(2025, 4, 11)

    @Test
    fun readOnlyLibraryShowsDayPhotosWithoutCopyingAndExplicitAttachSurvivesRevocation() =
        runBlocking {
            withSyntheticMedia(
                listOf(
                    Instant.parse("2026-10-21T03:00:00Z").toEpochMilli() to Color.rgb(42, 120, 200),
                    Instant.parse("2026-10-21T07:30:00Z").toEpochMilli() to Color.rgb(200, 90, 42),
                    Instant.parse("2026-10-20T05:00:00Z").toEpochMilli() to Color.rgb(60, 160, 80),
                ),
            ) {
                withFixture { session, db, mediaDir ->
                    val access = AtomicReference(SourceAccess.PARTIAL)
                    val consent = openConsent(initialEnabled = setOf(JournalSource.PHOTOS), access = access)
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    try {
                        val gallery = MediaStoreDayGallery(context, consent)
                        val repo = DayRepository(db, session)
                        val entries = EntriesRepository(db)
                        val composer = ComposerController(VaultComposerDrafts(entries, DraftSlot.New), scope)
                        val locale = context.resources.configuration.locales[0]
                        val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                        var attachedEvents = 0

                        compose.setContent {
                            val initial = remember { DayTimeline.open(today, kolkata) }
                            val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                            val sources = remember(initial.request) { DayTimelineLanes(initial) }
                            val photos = rememberDayPhotoLane(gallery, sources) { true }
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
                                    onPreviousDay = {},
                                    onNextDay = null,
                                    onAdd = {},
                                    onOpenEntry = {},
                                    onOpenPerson = {},
                                    onOpenTag = {},
                                    onOpenMood = { _, _ -> },
                                    onRetry = {},
                                    libraryCount = { DayLibraryCount(photos) },
                                    libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
                                    libraryPaging = { DayPhotoPaging(photos, gallery) { true } },
                                )
                                DayGalleryViewer(
                                    gallery = gallery,
                                    lane = photos,
                                    isCurrent = { true },
                                    attach = { photo, viewerCurrent ->
                                        gallery.withCurrentReference(initial.request, photo) { uri ->
                                            composer.attachGalleryPhoto(today, viewerCurrent) { draft ->
                                                val intake = PhotoIntake(db, session)
                                                val request = intake.begin(draft, PhotoSource.PICKER) ?: return@attachGalleryPhoto false
                                                try {
                                                    intake
                                                        .attachSelected(request, context.contentResolver, listOf(uri))
                                                        .singleOrNull() is PhotoItem.Attached
                                                } finally {
                                                    request.cancel()
                                                }
                                            }
                                        } ?: GalleryAttachment.UNAVAILABLE
                                    },
                                    onAttached = {
                                        attachedEvents++
                                        photos.selected = null
                                    },
                                )
                            }
                        }

                        val twoCount = context.resources.getQuantityString(R.plurals.day_library_photo_count, 2, 2)
                        val libraryTitle = context.getString(R.string.day_source_library)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isNotEmpty()
                        }
                        assertEquals(2, compose.onAllNodesWithText(libraryTitle).fetchSemanticsNodes().size)

                        // Read-only privacy: neither library image is copied into the encrypted vault before explicit attach.
                        val preAttachVaultFiles = mediaDir.walkTopDown().filter { it.isFile }.toList()
                        assertTrue(
                            "Expected no vault media files before explicit attach, found $preAttachVaultFiles",
                            preAttachVaultFiles.isEmpty(),
                        )
                        assertTrue(
                            "Expected no composer attachments before explicit attach",
                            composer.state.value.mediaIds
                                .isEmpty(),
                        )

                        // Open viewer from first library photo row and explicitly attach one copy.
                        compose.onAllNodesWithText(libraryTitle)[0].performClick()
                        val attachLabel = context.getString(R.string.day_library_attach)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(attachLabel).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithText(attachLabel).performClick()
                        compose.waitUntil(8_000) { attachedEvents == 1 }

                        val attachedMediaIds = composer.state.value.mediaIds
                        assertEquals(1, attachedMediaIds.size)
                        val attachedId = attachedMediaIds.single()

                        // Revoke library permission: references and count pill disappear immediately,
                        // while the explicitly attached encrypted copy remains readable.
                        access.set(SourceAccess.REVOKED)
                        consent.refresh()
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodesWithText(libraryTitle).fetchSemanticsNodes().isEmpty()
                        }
                        assertEquals(GalleryResult.Denied, gallery.page(today.let { DayTimeline.open(it, kolkata).request }))

                        val readAfterRevoke = db.media.openMedia(attachedId)
                        assertTrue(
                            "Expected attached encrypted copy to remain readable after revocation, got $readAfterRevoke",
                            readAfterRevoke is MediaReadResult.Ready,
                        )
                        (readAfterRevoke as MediaReadResult.Ready).stream.use { stream ->
                            assertTrue("Expected non-empty decrypted photo stream", stream.readBytes().isNotEmpty())
                        }
                    } finally {
                        scope.cancel()
                        consent.close()
                    }
                }
            }
        }

    @Test
    fun dateNavigationDisablingAndLargeTextDarkModePreserveControls() =
        runBlocking {
            withSyntheticMedia(
                listOf(
                    Instant.parse("2026-10-21T03:00:00Z").toEpochMilli() to Color.rgb(30, 100, 180),
                    Instant.parse("2026-10-21T08:00:00Z").toEpochMilli() to Color.rgb(180, 70, 30),
                    Instant.parse("2026-10-20T06:00:00Z").toEpochMilli() to Color.rgb(50, 150, 70),
                ),
            ) {
                withFixture { session, db, _ ->
                    val access = AtomicReference(SourceAccess.READY)
                    val consent = openConsent(initialEnabled = setOf(JournalSource.PHOTOS), access = access)
                    try {
                        val gallery = MediaStoreDayGallery(context, consent)
                        val repo = DayRepository(db, session)
                        val locale = context.resources.configuration.locales[0]
                        val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                        var currentDate by mutableStateOf(today)
                        var darkLarge by mutableStateOf(false)

                        compose.setContent {
                            val initial = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                            val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                            val sources = remember(initial.request) { DayTimelineLanes(initial) }
                            val photos = rememberDayPhotoLane(gallery, sources) { true }
                            val timeline by sources.timeline.collectAsState()
                            val baseDensity = LocalDensity.current
                            CompositionLocalProvider(
                                LocalDensity provides
                                    Density(
                                        baseDensity.density,
                                        fontScale = if (darkLarge) 2.0f else baseDensity.fontScale,
                                    ),
                            ) {
                                KladdeTheme(darkTheme = darkLarge, reducedMotion = true) {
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
                                            onPreviousDay = { currentDate = currentDate.minusDays(1) },
                                            onNextDay =
                                                currentDate
                                                    .plusDays(1)
                                                    .takeIf { it <= today }
                                                    ?.let { next -> { currentDate = next } },
                                            onAdd = {},
                                            onOpenEntry = {},
                                            onOpenPerson = {},
                                            onOpenTag = {},
                                            onOpenMood = { _, _ -> },
                                            onRetry = {},
                                            libraryCount = { DayLibraryCount(photos) },
                                            libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
                                            libraryPaging = { DayPhotoPaging(photos, gallery) { true } },
                                        )
                                    }
                                }
                            }
                        }

                        val twoCount = context.resources.getQuantityString(R.plurals.day_library_photo_count, 2, 2)
                        val oneCount = context.resources.getQuantityString(R.plurals.day_library_photo_count, 1, 1)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isNotEmpty()
                        }

                        // Navigate to yesterday -> count updates from 2 to 1.
                        compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).performClick()
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(oneCount).fetchSemanticsNodes().isNotEmpty() &&
                                compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isEmpty()
                        }

                        // Jump to empty historical day -> no library photos or count.
                        compose.runOnUiThread { currentDate = emptyHistory }
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(context.getString(R.string.day_no_posts)).fetchSemanticsNodes().isNotEmpty() &&
                                compose.onAllNodesWithText(oneCount).fetchSemanticsNodes().isEmpty()
                        }

                        // Return to today in dark mode + 2.0x font scale: controls remain visible.
                        compose.runOnUiThread {
                            darkLarge = true
                            currentDate = today
                        }
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
                        compose.onNodeWithText(context.getString(R.string.day_add)).assertIsDisplayed()
                        compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).assertIsDisplayed()

                        // Turn PHOTOS source off -> library rows and count disappear cleanly.
                        assertTrue(consent.setEnabled(JournalSource.PHOTOS, false))
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodesWithText(context.getString(R.string.day_no_posts)).fetchSemanticsNodes().isNotEmpty()
                        }
                    } finally {
                        consent.close()
                    }
                }
            }
        }

    @Test
    fun dayPhotoLibrarySwitchFeedbackStaysWithinBudget() =
        runBlocking {
            withSyntheticMedia(
                listOf(
                    Instant.parse("2026-10-21T03:00:00Z").toEpochMilli() to Color.rgb(30, 100, 180),
                    Instant.parse("2026-10-21T08:00:00Z").toEpochMilli() to Color.rgb(180, 70, 30),
                    Instant.parse("2026-10-20T06:00:00Z").toEpochMilli() to Color.rgb(50, 150, 70),
                ),
            ) {
                withFixture { session, db, _ ->
                    val access = AtomicReference(SourceAccess.READY)
                    val consent = openConsent(initialEnabled = setOf(JournalSource.PHOTOS), access = access)
                    try {
                        val gallery = MediaStoreDayGallery(context, consent)
                        val repo = DayRepository(db, session)
                        val locale = context.resources.configuration.locales[0]
                        val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                        var currentDate by mutableStateOf(today)

                        compose.setContent {
                            val initial = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                            val journal by remember(repo, initial.request) { repo.observe(initial.request) }.collectAsState(initial = null)
                            val sources = remember(initial.request) { DayTimelineLanes(initial) }
                            val photos = rememberDayPhotoLane(gallery, sources) { true }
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
                                    onPreviousDay = { currentDate = yesterday },
                                    onNextDay = { currentDate = today },
                                    onAdd = {},
                                    onOpenEntry = {},
                                    onOpenPerson = {},
                                    onOpenTag = {},
                                    onOpenMood = { _, _ -> },
                                    onRetry = {},
                                    libraryCount = { DayLibraryCount(photos) },
                                    libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
                                    libraryPaging = { DayPhotoPaging(photos, gallery) { true } },
                                )
                            }
                        }

                        val twoCount = context.resources.getQuantityString(R.plurals.day_library_photo_count, 2, 2)
                        val oneCount = context.resources.getQuantityString(R.plurals.day_library_photo_count, 1, 1)
                        compose.waitUntil(8_000) {
                            compose.onAllNodesWithText(twoCount).fetchSemanticsNodes().isNotEmpty()
                        }

                        val samplesMs = mutableListOf<Long>()
                        repeat(10) { i ->
                            val targetDate = if (i % 2 == 0) yesterday else today
                            val expectedCount = if (i % 2 == 0) oneCount else twoCount
                            val startNs = System.nanoTime()
                            compose.runOnUiThread { currentDate = targetDate }
                            compose.waitUntil(5_000) {
                                compose.onAllNodesWithText(expectedCount).fetchSemanticsNodes().isNotEmpty()
                            }
                            samplesMs += (System.nanoTime() - startNs) / 1_000_000L
                        }
                        val sorted = samplesMs.sorted()
                        val median = sorted[sorted.size / 2]
                        val max = sorted.last()
                        Log.i("K28Perf", "gallery_day_switch_samples_ms=$samplesMs median_ms=$median max_ms=$max")
                        assertTrue("Expected median gallery day switch <= 500 ms, got ${median}ms ($samplesMs)", median <= 500L)
                    } finally {
                        consent.close()
                    }
                }
            }
        }

    private suspend fun openConsent(
        initialEnabled: Set<JournalSource>,
        access: AtomicReference<SourceAccess>,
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
                if (source == JournalSource.PHOTOS) access.get() else SourceAccess.DISABLED
            }.apply { setForeground(true) }
    }

    private suspend fun withSyntheticMedia(
        specs: List<Pair<Long, Int>>,
        block: suspend (List<Uri>) -> Unit,
    ) {
        val resolver = context.contentResolver
        val inserted = mutableListOf<Uri>()
        val exifTimeFormatter =
            java.time.format.DateTimeFormatter
                .ofPattern("yyyy:MM:dd HH:mm:ss")
        try {
            specs.forEachIndexed { idx, (takenMs, color) ->
                val zoned = Instant.ofEpochMilli(takenMs).atZone(kolkata)
                val temp = File.createTempFile("kladde-syn-$idx-", ".jpg", context.cacheDir)
                val jpegBytes =
                    try {
                        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                        try {
                            temp.outputStream().use { out ->
                                check(bmp.compress(Bitmap.CompressFormat.JPEG, 92, out))
                            }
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
                        put(MediaStore.Images.Media.DISPLAY_NAME, "kladde_syn_${UUID.randomUUID()}_$idx.jpg")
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

    private suspend fun withFixture(block: suspend (VaultSession, KladdeDatabase, File) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        try {
            val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
            block(session, db, mediaDir)
        } finally {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }
}
