package com.kladde.app.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedPosition
import com.kladde.app.feed.FeedRepository
import com.kladde.app.feed.FeedScreen
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaPurpose
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaSizeLimitException
import com.kladde.app.media.PublishStep
import com.kladde.app.media.TIMELINE_PREVIEW_MAX_BYTES
import com.kladde.app.media.TIMELINE_PREVIEW_MAX_EDGE
import com.kladde.app.media.loadTimelinePreview
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TimelinePhotoPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onlyBoundedOwnedFirstDerivativeIsReadAndOriginalSurvivesPreviewFailure() {
        Fixture().use { fixture ->
            val db = fixture.db
            val input = syntheticBook()
            val rows =
                runBlocking {
                    val original = fixture.publish("Blue notebook at the station.", 700, input, true)
                    val old = fixture.publish("Older restored-style photograph.", 690, input, false)
                    val other = fixture.publish("Second new photograph.", 680, input, true, camera = true)
                    var staged = 0
                    db.media.onPublishStep = {
                        if (it == PublishStep.STAGING && ++staged == 2) throw IOException("Preview staging interrupted")
                    }
                    val failed =
                        try {
                            fixture.publish("Original survived an optional preview failure.", 670, input, true)
                        } finally {
                            db.media.onPublishStep = {}
                        }
                    val failedMedia =
                        db
                            .mediaDao()
                            .getEntryMedia(failed)
                            .single()
                            .mediaId
                    assertNull(db.mediaStorageDao().thumbnail(failedMedia))
                    val durable = db.media.openMedia(failedMedia) as MediaReadResult.Ready
                    assertEquals(MAX_PHOTO_BYTES.toLong(), durable.byteCount)
                    durable.stream.close()
                    val first =
                        db
                            .mediaDao()
                            .getEntryMedia(original)
                            .single()
                            .mediaId
                    val second =
                        db
                            .mediaDao()
                            .getEntryMedia(other)
                            .single()
                            .mediaId
                    val oldMedia =
                        db
                            .mediaDao()
                            .getEntryMedia(old)
                            .single()
                            .mediaId
                    db.media.link(MediaOwner.Entry(original), second)
                    db.media.link(MediaOwner.Entry(old), second)
                    val window = FeedRepository(db).read(null).window
                    assertEquals(2, window.attachments.getValue(original).photos)
                    assertEquals(2, window.attachments.getValue(old).photos)
                    assertEquals(setOf(original, other), window.photoPreviews.keys)
                    assertEquals(first, window.photoPreviews.getValue(original).sourceId)
                    assertEquals(second, window.photoPreviews.getValue(other).sourceId)
                    assertNull(db.mediaStorageDao().thumbnail(oldMedia))
                    assertTrue(db.mediaStorageDao().thumbnail(first)!!.byteCount in 1..TIMELINE_PREVIEW_MAX_BYTES.toLong())
                    val thumb = window.photoPreviews.getValue(original)
                    val overCap =
                        ByteArray(TIMELINE_PREVIEW_MAX_BYTES + 1).apply {
                            input.copyInto(this, 0, 0, minOf(input.size, size))
                        }
                    assertTrue(
                        runCatching { db.media.writeThumbnail(first, overCap.inputStream(), "image/jpeg") }
                            .exceptionOrNull() is MediaSizeLimitException,
                    )
                    assertEquals(thumb.objectId, db.mediaStorageDao().thumbnail(first)?.objectId)
                    db.media.bitmaps.clear()
                    val reads = CopyOnWriteArrayList<Pair<MediaPurpose, Long>>()
                    db.media.onReadObject = { purpose, count -> reads.add(purpose to count) }
                    val shown = loadTimelinePreview(db.media, original, first, thumb.objectId)
                    assertNotNull(shown)
                    assertTrue(maxOf(shown!!.width, shown.height) <= TIMELINE_PREVIEW_MAX_EDGE)
                    assertEquals(listOf(MediaPurpose.THUMBNAIL), reads.map { it.first })
                    assertNull(loadTimelinePreview(db.media, old, first, thumb.objectId))
                    assertNull(loadTimelinePreview(db.media, original, first, "wrong-id"))
                    assertEquals(1, reads.size)
                    Fixture().use { otherVault ->
                        assertNull(loadTimelinePreview(otherVault.db.media, original, first, thumb.objectId))
                    }
                    assertEquals(1, reads.size)
                    db.media.unlink(MediaOwner.Entry(original), first)
                    assertNull(loadTimelinePreview(db.media, original, first, thumb.objectId))
                    db.media.reconcile()
                    assertNull(db.mediaStorageDao().thumbnail(first))
                    assertFalse(File(fixture.mediaDir, thumb.objectId).exists())
                    val remaining = FeedRepository(db).read(null).window
                    assertEquals(second, remaining.photoPreviews.getValue(original).sourceId)
                    db.media.bitmaps.clear()
                    val corrupted = remaining.photoPreviews.getValue(other)
                    File(fixture.mediaDir, corrupted.objectId).writeBytes(byteArrayOf(1, 2, 3))
                    assertNull(loadTimelinePreview(db.media, other, second, corrupted.objectId))
                    assertEquals(1, remaining.attachments.getValue(other).photos)
                    assertTrue(reads.all { it.first == MediaPurpose.THUMBNAIL && it.second <= TIMELINE_PREVIEW_MAX_BYTES })
                    corrupted
                }
            fixture.session.close()
            assertNull(runBlocking { loadTimelinePreview(db.media, rows.entryId, rows.sourceId, rows.objectId) })
            assertTrue(File(fixture.mediaDir, rows.objectId).delete())
            VaultSession(fixture.generation, fixture.key).use { reopened ->
                runBlocking {
                    val reopenedDb = KladdeDatabaseFactory.openForSession(fixture.context, reopened, VaultOpenMode.EXISTING)
                    val window = FeedRepository(reopenedDb).read(null).window
                    assertNull(window.photoPreviews[rows.entryId])
                    assertEquals(1, window.attachments.getValue(rows.entryId).photos)
                }
            }
        }
    }

    @Test
    fun committedOriginalRecoversOnceWhenDerivativePublicationIsInterrupted() {
        val jpeg = syntheticBook()
        for (lock in listOf(false, true)) {
            Fixture().use { fixture ->
                val db = fixture.db
                val durable = CompletableDeferred<Unit>()
                val derivativePublished = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                runBlocking {
                    val entries = EntriesRepository(db)
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    val intake = PhotoIntake(db, fixture.session)
                    var publishedFiles = 0
                    db.media.onPublishStep = { step ->
                        if (step == PublishStep.COMMITTED) durable.complete(Unit)
                        if (step == PublishStep.FILE_PUBLISHED && ++publishedFiles == 2) {
                            derivativePublished.complete(Unit)
                            check(release.await(15, TimeUnit.SECONDS))
                        }
                    }
                    val job =
                        async(Dispatchers.IO) {
                            intake.attachSelected(
                                checkNotNull(intake.begin(draft.stamp.id, PhotoSource.PICKER)),
                                listOf(Uri.parse("content://synthetic/derivative-interruption")),
                            ) { jpeg.inputStream() }
                        }
                    try {
                        withTimeout(20_000) {
                            durable.await()
                            derivativePublished.await()
                        }
                        if (lock) fixture.session.invalidate() else job.cancel()
                    } finally {
                        release.countDown()
                    }
                    assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
                    fixture.session.close()
                    assertEquals(
                        2,
                        fixture.mediaDir
                            .list()
                            .orEmpty()
                            .size,
                    )
                    VaultSession(fixture.generation, fixture.key).use { reopened ->
                        val restored = KladdeDatabaseFactory.openForSession(fixture.context, reopened, VaultOpenMode.EXISTING)
                        val recovered = checkNotNull(EntriesRepository(restored).recover(DraftSlot.New))
                        val id = recovered.stamp.mediaIds.single()
                        assertEquals(draft.stamp.id, recovered.stamp.id)
                        assertEquals(listOf(id), restored.mediaDao().getAllIds())
                        assertTrue(restored.mediaStorageDao().thumbnails().isEmpty())
                        assertEquals(
                            setOf(id),
                            fixture.mediaDir
                                .list()
                                .orEmpty()
                                .toSet(),
                        )
                        val original = restored.media.openMedia(id) as MediaReadResult.Ready
                        assertTrue(original.stream.use { it.readBytes() }.contentEquals(jpeg))
                        // A surviving original is still publishable and a later derivative remains session-scoped.
                        val published = EntriesRepository(restored).publish(recovered.stamp) as PublishResult.Published
                        inspectPhoto(jpeg, jpeg.size).use {
                            com.kladde.app.media
                                .writeTimelinePreview(restored.media, id, it.bitmap)
                        }
                        val ref =
                            FeedRepository(restored)
                                .read(null)
                                .window.photoPreviews
                                .getValue(published.entryId)
                        assertNotNull(loadTimelinePreview(restored.media, ref.entryId, ref.sourceId, ref.objectId))
                        assertTrue(restored.media.bitmaps.count() > 0)
                        reopened.close()
                        assertEquals(0, restored.media.bitmaps.count())
                        assertNull(loadTimelinePreview(restored.media, ref.entryId, ref.sourceId, ref.objectId))
                    }
                }
            }
        }
    }

    @Test
    fun coldNativeFeedScrollReadsNoOriginalsAndOpensExactPost() {
        Fixture().use { fixture ->
            val db = fixture.db
            val source = syntheticBook()
            val args = InstrumentationRegistry.getArguments()
            val evidence = args.getString("kladdeTimelinePhotoEvidence") == "true"
            val dark = args.getString("kladdeTimelinePhotoTheme") == "dark"
            val theme = if (dark) "dark" else "light"
            val body = "Found this little notebook at the station. The blue cover caught the afternoon light."
            val oldBody = "A photograph from an older journal. Its original is still available in Detail."
            val longBody =
                "Early sunlight, a cup of tea, and a walk in the park. Nothing spectacular today. " +
                    "I wanted to remember the ordinary part.\n\nThe afternoon was quiet."
            val readCounters = CopyOnWriteArrayList<Pair<MediaPurpose, Long>>()
            val importMs = mutableListOf<Long>()
            val derivativeTailMs = mutableListOf<Double>()
            var originalCommittedNs = 0L
            db.media.onPublishStep = { step ->
                if (step == PublishStep.COMMITTED) originalCommittedNs = SystemClock.elapsedRealtimeNanos()
            }
            val afterImport: () -> Unit = { derivativeTailMs += (SystemClock.elapsedRealtimeNanos() - originalCommittedNs) / 1_000_000.0 }
            val laterPhotos = mutableListOf<String>()
            var controlMs = 0L
            val photoId =
                runBlocking {
                    fixture.publish("Coffee outside before the city woke up.", 750, null, false)
                    val started = SystemClock.elapsedRealtime()
                    val selected = fixture.publish(body, 740, source, true, imported = afterImport)
                    importMs += SystemClock.elapsedRealtime() - started
                    val controlStart = SystemClock.elapsedRealtime()
                    fixture.publish(oldBody, 730, source, false)
                    controlMs = SystemClock.elapsedRealtime() - controlStart
                    fixture.publish(longBody, 720, null, false)
                    for (i in 0..4) {
                        val before = SystemClock.elapsedRealtime()
                        laterPhotos += fixture.publish("Quiet photograph $i", 710 - i, source, true, imported = afterImport)
                        importMs += SystemClock.elapsedRealtime() - before
                    }
                    db.media.onPublishStep = {}
                    db.media.bitmaps.clear()
                    db.media.onReadObject = { purpose, count -> readCounters.add(purpose to count) }
                    selected
                }
            val showing = mutableStateOf(true)
            val opened = mutableListOf<String>()
            val started = SystemClock.elapsedRealtime()
            val repository = FeedRepository(db, pageSize = 3)
            val position = FeedPosition()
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
                                actions = FeedActions(profile = {}, openEntry = { opened += it }),
                            )
                        }
                    }
                }
                compose.waitUntil(20_000) {
                    compose
                        .onAllNodesWithTag("feed-photo-preview-ready:$photoId", useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                compose.onNodeWithText(body).assertIsDisplayed()
                compose
                    .onAllNodesWithTag("feed-photo-preview-ready:$photoId", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .also { assertTrue(it.isNotEmpty()) }
                if (evidence) {
                    save(fixture.context, "timeline-photo-$theme-preview.png")
                    val thumb =
                        runBlocking {
                            val id =
                                db
                                    .mediaDao()
                                    .getEntryMedia(photoId)
                                    .single()
                                    .mediaId
                            checkNotNull(db.mediaStorageDao().thumbnail(id)).also { db.mediaStorageDao().removeThumbnail(id) }
                        }
                    compose.waitUntil(20_000) {
                        compose
                            .onAllNodesWithTag("feed-photo-preview:$photoId", useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .isEmpty()
                    }
                    save(fixture.context, "timeline-photo-$theme-same-post-count-control.png")
                    runBlocking { db.mediaStorageDao().writeThumbnail(thumb) }
                    compose.waitUntil(20_000) {
                        compose
                            .onAllNodesWithTag("feed-photo-preview-ready:$photoId", useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                }
                compose.onNodeWithText(body).performTouchInput { click() }
                compose.runOnIdle { assertEquals(listOf(photoId), opened) }
                val feed = compose.onNodeWithTag("journal-feed")
                feed.performScrollToNode(hasText(oldBody))
                compose.onNodeWithText(oldBody).assertIsDisplayed()
                if (evidence) save(fixture.context, "timeline-photo-$theme-old-count.png")
                feed.performScrollToNode(hasText(longBody))
                compose.onNodeWithText(longBody).assertIsDisplayed()
                for (i in 0..4) {
                    val text = "Quiet photograph $i"
                    compose.waitUntil(20_000) {
                        runCatching {
                            feed.performScrollToNode(hasText(text))
                            true
                        }.getOrDefault(false)
                    }
                    compose.onNodeWithText(text).assertIsDisplayed()
                    val tag = "feed-photo-preview-ready:${laterPhotos[i]}"
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                compose.waitForIdle()
                assertTrue(readCounters.size >= 6)
                assertTrue(readCounters.all { it.first == MediaPurpose.THUMBNAIL && it.second in 1..TIMELINE_PREVIEW_MAX_BYTES.toLong() })
                if (evidence) {
                    fixture.context
                        .openFileOutput("timeline-photo-$theme-metrics.txt", Context.MODE_PRIVATE)
                        .bufferedWriter()
                        .use { writer ->
                            writer.write(
                                "Synthetic 4032×3024 JPEG padded to exact $MAX_PHOTO_BYTES bytes; " +
                                    "import+publish ms (new, 6 trials): $importMs; " +
                                    "replicated legacy count-only import+publish ms (one trial): $controlMs",
                            )
                            writer.newLine()
                            writer.write(
                                "Post-durable-commit to picker attach result ms " +
                                    "(derivation plus normal tail, 6 trials): $derivativeTailMs",
                            )
                            writer.newLine()
                            writer.write(
                                "Cold feed render+semantic scroll elapsed ms: " +
                                    "${SystemClock.elapsedRealtime() - started}; read objects: $readCounters; " +
                                    "underlying source open count zero.",
                            )
                            writer.newLine()
                            writer.write(
                                "Vault decoded bitmap cache bytes: ${db.media.bitmaps.sizeBytes()}; " +
                                    "not a process peak-memory or frame-time measurement.",
                            )
                        }
                }
            } finally {
                compose.runOnIdle { showing.value = false }
                compose.waitForIdle()
            }
        }
    }

    private fun save(
        context: Context,
        filename: String,
    ) {
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(
                compose
                    .onRoot()
                    .captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it),
            )
        }
    }

    private class Fixture : Closeable {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        val db: KladdeDatabase = runBlocking { KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE) }
        private val entries = EntriesRepository(db)

        suspend fun publish(
            body: String,
            minute: Int,
            jpeg: ByteArray?,
            preview: Boolean,
            camera: Boolean = false,
            imported: (() -> Unit)? = null,
        ): String {
            val moment =
                EntryMoment.fromInstant(
                    LocalDate
                        .now()
                        .atStartOfDay()
                        .plusMinutes(minute.toLong())
                        .toInstant(ZoneOffset.UTC),
                    ZoneOffset.UTC,
                )
            val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
            checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
            if (jpeg != null) {
                if (preview) {
                    val intake = PhotoIntake(db, session)
                    val item =
                        if (camera) {
                            padded(jpeg).use { intake.attachCamera(checkNotNull(intake.begin(draft.stamp.id, PhotoSource.CAMERA)), it) }
                        } else {
                            intake
                                .attachSelected(
                                    checkNotNull(intake.begin(draft.stamp.id, PhotoSource.PICKER)),
                                    listOf(Uri.parse("content://synthetic/timeline")),
                                ) { padded(jpeg) }
                                .single()
                        }
                    assertTrue(item is PhotoItem.Attached)
                    imported?.invoke()
                } else {
                    // Replicates the original picker buffer, validated decode and durable original import.
                    PhotoBytes().use { buffer ->
                        padded(jpeg).use { buffer.read(it, MAX_PHOTO_BYTES) {} }
                        buffer.useContents { data, size ->
                            val photo = inspectPhoto(data, size).use { it.image }
                            db.media.importImage(
                                MediaOwner.Draft(draft.stamp.id.value),
                                data.inputStream(0, size),
                                photo.width,
                                photo.height,
                                photo.mime,
                            )
                        }
                    }
                }
            }
            return (entries.publish(checkNotNull(entries.recover(DraftSlot.New)).stamp) as PublishResult.Published).entryId
        }

        override fun close() {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }

    private companion object {
        fun syntheticBook(): ByteArray {
            val image = Bitmap.createBitmap(4032, 3024, Bitmap.Config.ARGB_8888)
            return try {
                val canvas = Canvas(image)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                canvas.drawColor(Color.rgb(226, 203, 174))
                paint.color = Color.rgb(27, 58, 92)
                canvas.drawRoundRect(820f, 260f, 3290f, 2760f, 88f, 88f, paint)
                paint.color = Color.rgb(244, 229, 196)
                canvas.drawRoundRect(1040f, 470f, 3070f, 2550f, 40f, 40f, paint)
                paint.color = Color.rgb(22, 56, 92)
                paint.textSize = 190f
                canvas.drawText("FIELD NOTES", 1180f, 1250f, paint)
                canvas.drawText("December", 1180f, 1550f, paint)
                val pixels = IntArray(image.width)
                var seed = 601
                for (y in 0 until image.height) {
                    image.getPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
                    for (x in pixels.indices) {
                        seed = seed * 1664525 + 1013904223
                        val noise = ((seed ushr 24) % 25) - 12
                        val rgb = pixels[x]
                        pixels[x] =
                            Color.rgb(
                                (Color.red(rgb) + noise).coerceIn(0, 255),
                                (Color.green(rgb) + noise).coerceIn(0, 255),
                                (Color.blue(rgb) + noise).coerceIn(0, 255),
                            )
                    }
                    image.setPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
                }
                pixels.fill(0)
                ByteArrayOutputStream().use { output ->
                    check(image.compress(Bitmap.CompressFormat.JPEG, 92, output))
                    output.toByteArray()
                }
            } finally {
                image.recycle()
            }
        }

        // A valid full-resolution JPEG followed by ignored padding stresses the exact source-size cap.
        fun padded(jpeg: ByteArray): InputStream =
            SequenceInputStream(
                jpeg.inputStream(),
                object : InputStream() {
                    private var remaining = MAX_PHOTO_BYTES - jpeg.size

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
                        val count = minOf(remaining, length)
                        buffer.fill(0, offset, offset + count)
                        remaining -= count
                        return count
                    }
                },
            )
    }
}
