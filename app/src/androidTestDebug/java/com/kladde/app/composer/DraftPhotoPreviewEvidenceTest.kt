package com.kladde.app.composer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedPosition
import com.kladde.app.feed.FeedRepository
import com.kladde.app.feed.FeedScreen
import com.kladde.app.media.MediaPurpose
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.ORIGINAL_THUMBNAIL_MAX_EDGE
import com.kladde.app.photos.LoadedPhoto
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoSource
import com.kladde.app.photos.PhotoThumbnail
import com.kladde.app.photos.loadDraftSessionPhoto
import com.kladde.app.photos.loadSessionPhoto
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReferenceArray

/** Same native synthetic test for legacy and derivative-assisted draft previews; no production toggle. */
class DraftPhotoPreviewEvidenceTest {
    @get:Rule val compose = createComposeRule()
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val evidence get() = args.getString("kladdeDraftPhotoEvidence") == "true"
    private val dark get() = args.getString("kladdeDraftPhotoTheme") == "dark"
    private val theme get() = if (dark) "dark" else "light"
    private val expectDerived get() = args.getString("kladdeDraftPhotoExpected") != "legacy"

    @Test fun oneNewPhotoBeforeSave() = exercise(1)

    @Test fun threeNewPhotosBeforeSaveThenReorderRemoveAndPartialFailure() = exercise(3)

    /** Descriptive paired cold-bitmap probe; same encrypted post-import files, not a handset benchmark. */
    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun pairedIdenticalThumbnailRowFirstAndAllVisible() {
        assumeTrue("Opt-in paired preview measurement", args.getString("kladdeDraftPhotoPaired") == "true")
        Fixture(context).use { fixture ->
            val db = fixture.db
            val entries = EntriesRepository(db)
            val sources = List(3) { source(it, 8 + it) }
            val original =
                runBlocking {
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    val intake = PhotoIntake(db, fixture.session)
                    val sourceByUri = sources.associateBy(Source::uri)
                    val results =
                        intake.attachSelected(
                            checkNotNull(intake.begin(draft.stamp.id, PhotoSource.PICKER)),
                            sources.map(Source::uri),
                        ) { sourceByUri.getValue(it).open() }
                    assertTrue(results.all { it is PhotoItem.Attached })
                    checkNotNull(entries.recover(DraftSlot.New))
                }
            val ids = original.stamp.mediaIds
            assertEquals(3, ids.size)
            val draftId = original.stamp.id.value
            val centers = AtomicReferenceArray<Offset>(3)
            val display = mutableStateOf<PairedDisplay?>(null)
            val reads = CopyOnWriteArrayList<Pair<MediaPurpose, Long>>()
            db.media.onReadObject = { kind, length -> reads.add(kind to length) }
            val orders =
                listOf(
                    listOf(false, true),
                    listOf(true, false),
                    listOf(false, true),
                    listOf(true, false),
                )
            val rows = mutableListOf("phase\tpair\tmode\tfirstMs\tallMs\treads\tdecodedCacheBytes")

            fun ms(nanos: Long): Double = nanos / 1_000_000.0

            fun record(
                phase: String,
                pair: Int,
                derived: Boolean,
                first: Long,
                all: Long,
            ) {
                val actual = reads.toList()
                if (derived) {
                    assertEquals(3, actual.size)
                    assertTrue(actual.all { it.first == MediaPurpose.THUMBNAIL })
                    assertTrue(actual.all { it.second in 1..(128L * 1024) })
                } else {
                    assertEquals(
                        sources.map { it.byteCount.toLong() }.sorted(),
                        actual.filter { it.first == MediaPurpose.ATTACHMENT }.map { it.second }.sorted(),
                    )
                    assertEquals(3, actual.size)
                }
                rows +=
                    listOf(
                        phase,
                        pair,
                        if (derived) "derived" else "legacy",
                        ms(first),
                        ms(all),
                        actual,
                        db.media.bitmaps.sizeBytes(),
                    ).joinToString("\t")
            }
            try {
                compose.setContent {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        Column(Modifier.fillMaxSize().background(KladdeTheme.colors.canvas).padding(16.dp)) {
                            display.value?.let { mode ->
                                key(mode) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        ids.forEachIndexed { index, id ->
                                            PhotoThumbnail(
                                                db.media,
                                                id,
                                                context.getString(R.string.photo_open_preview, index + 1),
                                                size = 48.dp,
                                                modifier =
                                                    Modifier.onGloballyPositioned {
                                                        centers.set(index, it.boundsInRoot().center)
                                                    },
                                                draftId = if (mode.derived) draftId else null,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                // Measure first and all true visible colors in ONE captured root per polling step.
                // Both use the same layout and same encrypted inputs; clear only the app bitmap cache,
                // not the OS filesystem cache, which is warm after picker publication in both workflows.
                orders.forEachIndexed { pair, modes ->
                    modes.forEach { derived ->
                        compose.runOnIdle { display.value = null }
                        compose.waitForIdle()
                        db.media.bitmaps.clear()
                        reads.clear()
                        var started = 0L
                        var first = 0L
                        var all = 0L
                        compose.runOnIdle {
                            repeat(3) { centers.set(it, null) }
                            started = SystemClock.elapsedRealtimeNanos()
                            display.value = PairedDisplay(pair, derived)
                        }
                        compose.waitUntil(30_000) {
                            runCatching {
                                val points = (0..2).map { centers.get(it) }
                                if (points.any { it == null }) return@runCatching false
                                val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
                                val shown =
                                    try {
                                        points.mapIndexed { index, point ->
                                            val center = checkNotNull(point)
                                            val x = center.x.toInt()
                                            val y = center.y.toInt()
                                            x in 0 until bitmap.width && y in 0 until bitmap.height &&
                                                near(bitmap.getPixel(x, y), sources[index].color)
                                        }
                                    } finally {
                                        bitmap.recycle()
                                    }
                                val observed = SystemClock.elapsedRealtimeNanos() - started
                                if (shown.any { it } && first == 0L) first = observed
                                if (shown.all { it }) all = observed
                                shown.all { it }
                            }.getOrDefault(false)
                        }
                        assertTrue(first > 0 && all >= first)
                        record("visible", pair + 1, derived, first, all)
                    }
                }
                compose.runOnIdle { display.value = null }
                compose.waitForIdle()

                // Separate paired real loader completions from Compose capture/scheduling.
                // Launch all three exactly as concurrent thumbnail effects do.
                orders.forEachIndexed { pair, modes ->
                    modes.forEach { derived ->
                        db.media.bitmaps.clear()
                        reads.clear()
                        val (first, all) =
                            runBlocking {
                                coroutineScope {
                                    val started = SystemClock.elapsedRealtimeNanos()
                                    val completed =
                                        ids
                                            .mapIndexed { index, id ->
                                                async {
                                                    val photo =
                                                        if (derived) {
                                                            loadDraftSessionPhoto(db.media, draftId, id)
                                                        } else {
                                                            loadSessionPhoto(db.media, id, ORIGINAL_THUMBNAIL_MAX_EDGE)
                                                        }
                                                    val done = SystemClock.elapsedRealtimeNanos() - started
                                                    assertTrue(photo is LoadedPhoto.Ready)
                                                    val bitmap = (photo as LoadedPhoto.Ready).bitmap.asAndroidBitmap()
                                                    val centerPixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                                                    assertTrue(near(centerPixel, sources[index].color))
                                                    done
                                                }
                                            }.awaitAll()
                                    completed.min() to completed.max()
                                }
                            }
                        record("loader", pair + 1, derived, first, all)
                    }
                }
                // Original bytes and exact draft links survive both loaders.
                runBlocking {
                    ids.zip(sources).forEach { (id, input) ->
                        val actual = db.media.openMedia(id) as MediaReadResult.Ready
                        assertEquals(input.byteCount.toLong(), actual.byteCount)
                        assertArrayEquals(input.open().use(::sha256), actual.stream.use(::sha256))
                    }
                    assertEquals(original, entries.recover(DraftSlot.New))
                }
                context.openFileOutput("draft-photo-paired-$theme.tsv", Context.MODE_PRIVATE).bufferedWriter().use {
                    it.write(rows.joinToString("\n"))
                    it.newLine()
                    it.write(
                        "# Same real 8/9/10 MiB synthetic 4032x3024 inputs; AB/BA order; " +
                            "bitmap cache cleared, OS cache not dropped. " +
                            "Native root captures include polling and test overhead; " +
                            "loader includes coroutine scheduling. " +
                            "All pixels/digests verified; no latency guarantee.",
                    )
                    it.newLine()
                }
            } finally {
                compose.runOnIdle { display.value = null }
                compose.waitForIdle()
                db.media.onReadObject = null
                db.media.bitmaps.clear()
            }
        }
    }

    private data class PairedDisplay(
        val pair: Int,
        val derived: Boolean,
    )

    private fun exercise(count: Int) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val showing = mutableStateOf(true)
        Fixture(context).use { fixture ->
            val db = fixture.db
            val entries = EntriesRepository(db)
            val draft =
                runBlocking {
                    val day = LocalDate.now()
                    val time =
                        day
                            .atStartOfDay()
                            .plusMinutes(900)
                            .toInstant(ZoneOffset.UTC)
                            .toEpochMilli()
                    db.entryDao().insert(
                        EntryEntity(
                            "earlier-draft-photo-fixture",
                            "Tea outside before it rained.",
                            time,
                            "UTC",
                            0,
                            day.toString(),
                            900,
                            createdMs = time,
                            updatedMs = time,
                        ),
                    )
                    val initial = checkNotNull(entries.begin(DraftSlot.New))
                    checkNotNull(entries.autosave(initial.stamp.id, 1, initial.payload.copy(body = "Notebook photos from the station.")))
                }
            val sources = if (count == 1) listOf(source(0, 25)) else List(count) { source(it, 8 + it) }
            val repository = FeedRepository(db)
            val position = FeedPosition()
            val controller = ComposerController(VaultComposerDrafts(entries), scope)
            val reads = CopyOnWriteArrayList<Pair<MediaPurpose, Long>>()
            db.media.onReadObject = { kind, length -> reads.add(kind to length) }
            var afterImport = 0L
            try {
                compose.setContent {
                    if (showing.value) {
                        KladdeTheme(darkTheme = dark, reducedMotion = true) {
                            FeedScreen(
                                repository,
                                position,
                                fixture.session.generationId,
                                "Me",
                                null,
                                actions = FeedActions(profile = {}),
                                editor = { collapsed, height ->
                                    ComposerBar(
                                        controller,
                                        PortablePreferences(),
                                        collapsed,
                                        height,
                                        media = db.media,
                                        homeCapture = true,
                                    )
                                },
                            )
                        }
                    }
                }
                compose.waitUntil(15_000) {
                    controller.state.value.editable && controller.state.value.draftId == draft.stamp.id
                }
                val intake = PhotoIntake(db, fixture.session)
                val uri = sources.associateBy(Source::uri)
                val request = checkNotNull(intake.begin(draft.stamp.id, PhotoSource.PICKER))
                val imported =
                    controller.finishPicker(draft.stamp.id) {
                        intake.attachSelected(request, sources.map(Source::uri)) { uri.getValue(it).open() }.also { result ->
                            assertTrue(result.all { it is PhotoItem.Attached })
                            db.media.bitmaps.clear()
                            reads.clear()
                            afterImport = SystemClock.elapsedRealtimeNanos()
                        }
                    }
                runBlocking { imported.join() }
                compose.waitUntil(30_000) {
                    controller.state.value.mediaIds.size == count && controller.state.value.work == null
                }
                val ids = controller.state.value.mediaIds
                sources.forEachIndexed { i, input ->
                    waitForPixels(preview(i + 1), input.color)
                }
                val previewElapsedMs = (SystemClock.elapsedRealtimeNanos() - afterImport) / 1_000_000.0
                val previewReads = reads.toList()
                val originalReads = previewReads.filter { it.first == MediaPurpose.ATTACHMENT }
                if (expectDerived) {
                    assertTrue(originalReads.isEmpty())
                    assertTrue(previewReads.count { it.first == MediaPurpose.THUMBNAIL } >= count)
                } else {
                    assertTrue(originalReads.map { it.second }.containsAll(sources.map { it.byteCount.toLong() }))
                }
                val cacheBytes = db.media.bitmaps.sizeBytes()
                if (evidence) save("draft-photo-$theme-$count-attached.png")

                // This is a deliberate full viewer, not the preceding thumbnail measurement.
                val beforeViewer = reads.size
                preview(1).assertIsDisplayed().performTouchInput { click() }
                val viewer = compose.onNodeWithContentDescription(context.getString(R.string.photo_viewer_item_label, 1, count))
                waitForPixels(viewer, sources.first().color)
                val viewerReads = reads.drop(beforeViewer)
                assertTrue(viewerReads.any { it.first == MediaPurpose.ATTACHMENT && it.second == sources.first().byteCount.toLong() })
                if (evidence) save("draft-photo-$theme-$count-viewer.png", viewer)
                compose.onNodeWithText(context.getString(R.string.action_close)).performClick()

                // Verify the actual imported original bytes independently; don't count this as a thumbnail read.
                runBlocking {
                    ids.zip(sources).forEach { (id, input) ->
                        val original = db.media.openMedia(id) as MediaReadResult.Ready
                        assertEquals(input.byteCount.toLong(), original.byteCount)
                        assertArrayEquals(input.open().use(::sha256), original.stream.use(::sha256))
                    }
                }

                if (count == 3) {
                    val earlier = context.getString(R.string.composer_move_attachment_earlier)
                    val later = context.getString(R.string.composer_move_attachment_later)
                    option(1).assertIsDisplayed().performTouchInput { click() }
                    compose.onNodeWithText(earlier).assertIsNotEnabled()
                    compose.onNodeWithText(later).assertIsEnabled().performClick()
                    compose.waitUntil(12_000) { controller.state.value.mediaIds == listOf(ids[1], ids[0], ids[2]) }
                    waitForPixels(preview(1), sources[1].color)
                    waitForPixels(preview(2), sources[0].color)
                    option(3).assertIsDisplayed().performTouchInput { click() }
                    compose.onNodeWithText(later).assertIsNotEnabled()
                    compose.onNodeWithText(context.getString(R.string.composer_remove_attachment, 3)).performClick()
                    compose.waitUntil(12_000) { controller.state.value.mediaIds == listOf(ids[1], ids[0]) }
                    assertEquals(listOf(ids[1], ids[0]), runBlocking { entries.recover(DraftSlot.New)?.stamp?.mediaIds })
                    if (evidence) save("draft-photo-$theme-$count-reorder-remove.png")

                    // Actual partial import: first valid, second invalid. Preserve prior successful media and ordinal.
                    val valid = source(3, 2)
                    val bad = Uri.parse("content://synthetic/draft-photo/invalid")
                    val next = checkNotNull(intake.begin(draft.stamp.id, PhotoSource.PICKER))
                    val partial =
                        controller.finishPicker(draft.stamp.id) {
                            intake.attachSelected(next, listOf(valid.uri, bad)) { chosen ->
                                if (chosen == valid.uri) valid.open() else byteArrayOf(1, 2, 3, 4, 5).inputStream()
                            }
                        }
                    runBlocking { partial.join() }
                    compose.waitUntil(20_000) {
                        controller.state.value.mediaIds.size == 3 && controller.state.value.problem == ComposerProblem.PARTIAL_MEDIA
                    }
                    val actualFailure = context.getString(R.string.photo_import_invalid, 2)
                    compose.onNodeWithText(actualFailure).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText(context.getString(R.string.photo_import_partial)).assertIsDisplayed()
                    assertEquals(
                        listOf(ids[1], ids[0]),
                        controller.state.value.mediaIds
                            .take(2),
                    )
                    if (evidence) save("draft-photo-$theme-$count-partial.png")
                }
                val durable = runBlocking { checkNotNull(entries.recover(DraftSlot.New)) }
                assertEquals(draft.stamp.id, durable.stamp.id)
                assertEquals(draft.payload.body, durable.payload.body)
                assertEquals(listOf("earlier-draft-photo-fixture"), runBlocking { db.entryDao().getAll().map { it.id } })
                if (evidence) {
                    context.openFileOutput("draft-photo-$theme-$count-metrics.txt", Context.MODE_PRIVATE).bufferedWriter().use {
                        it.write(
                            "Expected mode: ${if (expectDerived) "derived" else "legacy"}; " +
                                "synthetic JPEG 4032×3024, padded exact sizes bytes: ${sources.map(Source::byteCount)}",
                        )
                        it.newLine()
                        it.write(
                            "After actual PhotoIntake completed → visible pixel checks ms: $previewElapsedMs " +
                                "(Compose/test overhead included; not frame timing)",
                        )
                        it.newLine()
                        it.write("Measured cold draft preview object opens, purpose/declared bytes: $previewReads")
                        it.newLine()
                        it.write("Decoded cache bytes: $cacheBytes; not process peak memory.")
                        it.newLine()
                        it.write(
                            "Deliberate original viewer object opens: $viewerReads; " +
                                "imported source digests matched originals exactly. Save not performed.",
                        )
                    }
                }
            } finally {
                compose.runOnIdle { showing.value = false }
                compose.waitForIdle()
                scope.cancel()
            }
        }
    }

    private fun preview(index: Int) = compose.onNodeWithContentDescription(context.getString(R.string.photo_open_preview, index))

    private fun option(index: Int): SemanticsNodeInteraction {
        val label = context.getString(R.string.composer_attachment_options, index)
        return compose.onNode(hasText(label) or hasContentDescription(label))
    }

    private fun waitForPixels(
        node: SemanticsNodeInteraction,
        expected: Int,
    ) {
        compose.waitUntil(30_000) {
            runCatching {
                val image = node.captureToImage().asAndroidBitmap()
                val found = image.getPixel(image.width / 2, image.height / 2)
                near(found, expected)
            }.getOrDefault(false)
        }
        node.assertIsDisplayed()
    }

    private fun save(
        filename: String,
        node: SemanticsNodeInteraction = compose.onRoot(),
    ) {
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private class Fixture(
        val context: Context,
    ) : Closeable {
        private val generation = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val db: KladdeDatabase = runBlocking { KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE) }

        override fun close() {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }

    private data class Source(
        val uri: Uri,
        val jpeg: ByteArray,
        val byteCount: Int,
        val color: Int,
    ) {
        fun open(): InputStream =
            SequenceInputStream(
                jpeg.inputStream(),
                object : InputStream() {
                    private var remaining = byteCount - jpeg.size

                    override fun read(): Int =
                        if (remaining <= 0) {
                            -1
                        } else {
                            remaining--
                            0
                        }

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (remaining <= 0) return -1
                        val count = minOf(length, remaining)
                        buffer.fill(0, offset, offset + count)
                        remaining -= count
                        return count
                    }
                },
            )
    }

    private companion object {
        fun source(
            index: Int,
            sizeMiB: Int,
        ): Source {
            val colors = listOf(Color.rgb(31, 91, 171), Color.rgb(176, 78, 54), Color.rgb(43, 139, 91), Color.rgb(140, 76, 170))
            val selected = colors[index]
            val bitmap = Bitmap.createBitmap(4032, 3024, Bitmap.Config.ARGB_8888)
            val jpeg =
                try {
                    val canvas = Canvas(bitmap)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                    canvas.drawColor(Color.rgb(220, 206, 183))
                    paint.color = selected
                    canvas.drawRoundRect(600f, 260f, 3430f, 2760f, 90f, 90f, paint)
                    paint.color = Color.WHITE
                    paint.textSize = 200f
                    canvas.drawText("NOTES ${index + 1}", 900f, 600f, paint)
                    ByteArrayOutputStream().use { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
                        out.toByteArray()
                    }
                } finally {
                    bitmap.recycle()
                }
            val size = sizeMiB * 1024 * 1024
            check(jpeg.size < size)
            return Source(Uri.parse("content://synthetic/draft-photo/$index"), jpeg, size, selected)
        }

        fun near(
            found: Int,
            expected: Int,
        ): Boolean =
            kotlin.math.abs(Color.red(found) - Color.red(expected)) < 28 &&
                kotlin.math.abs(Color.green(found) - Color.green(expected)) < 28 &&
                kotlin.math.abs(Color.blue(found) - Color.blue(expected)) < 28

        fun sha256(stream: InputStream): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
            buffer.fill(0)
            return digest.digest()
        }
    }
}
