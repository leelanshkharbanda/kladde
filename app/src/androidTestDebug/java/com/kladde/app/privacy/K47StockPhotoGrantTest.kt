package com.kladde.app.privacy

import android.Manifest.permission.READ_CALENDAR
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.AndroidSourceAccess
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.events.AndroidCalendarProvider
import com.kladde.app.events.CalendarController
import com.kladde.app.events.CalendarResult
import com.kladde.app.gallery.DayPhotoLane
import com.kladde.app.gallery.GalleryOrderKey
import com.kladde.app.gallery.LibraryPhoto
import com.kladde.app.gallery.LibraryPhotoId
import com.kladde.app.gallery.MediaStoreDayGallery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class K47StockPhotoGrantTest {
    private val taken = Instant.parse("2011-02-03T12:00:00Z")
    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val state get() = context.getSharedPreferences("k47_stock_photo_grant", Context.MODE_PRIVATE)
    private val media get() = context.contentResolver

    @Test
    fun fullImageGrantLoadsTheOwnedFixtureThroughTheRealDayGallery() =
        runBlocking {
            requireDisposable()
            assertTrue(!state.contains("row"))
            val uri = insertPhoto()
            var saved = false
            try {
                withControllers(fullImages = true) { lane, gallery, queries ->
                    val photo = lane.photos.single { it.id == LibraryPhotoId(volume, ContentUris.parseId(uri)) }
                    assertEquals(taken.toEpochMilli(), photo.key.takenMs)
                    assertTrue(queries.get() > 0)
                    assertEquals(uri, gallery.withCurrentReference(lane.request, photo) { it })
                    saved =
                        state
                            .edit()
                            .putLong("row", photo.id.id)
                            .putLong("generation", photo.generationModified ?: -1L)
                            .putInt("pid", Process.myPid())
                            .commit()
                    assertTrue(saved)
                    Log.i("K47_STOCK_PHOTOS", "granted full=true selectedOnly=false dayPhoto=true realCalendar=true pid=${Process.myPid()}")
                }
            } finally {
                if (!saved) media.delete(uri, null, null)
            }
        }

    @Test
    fun nextProcessRejectsThePriorPhotoAfterOnlyTheImageGrantWasRevoked() =
        runBlocking {
            requireDisposable()
            val row = state.getLong("row", -1L)
            assertTrue(row > 0)
            val uri = Media.getContentUri(volume, row)
            try {
                val earlierPid = state.getInt("pid", -1)
                assertTrue(earlierPid > 0 && earlierPid != Process.myPid())
                val stale =
                    LibraryPhoto(
                        GalleryOrderKey(taken.toEpochMilli(), LibraryPhotoId(volume, row)),
                        state.getLong("generation", -1L).takeIf { it >= 0 },
                    )
                withControllers(fullImages = false) { lane, gallery, queries ->
                    assertTrue(lane.photos.isEmpty())
                    assertNull(lane.count)
                    assertNull(gallery.withCurrentReference<Unit>(lane.request, stale) { error("Revoked photo opened") })
                    assertEquals(0, queries.get())
                    // The test package owns this one row; the platform still lets its owner read it.
                    assertEquals(0xff, checkNotNull(media.openInputStream(uri)).use { it.read() })
                    Log.i(
                        "K47_STOCK_PHOTOS",
                        "revoked full=false selectedOnly=false dayPhoto=false photoQueries=0 realCalendar=true pid=${Process.myPid()}",
                    )
                }
            } finally {
                assertEquals(1, media.delete(uri, null, null))
                assertTrue(state.edit().clear().commit())
            }
        }

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("k47StockPhotos") == "disposable")
    }

    private suspend fun withControllers(
        fullImages: Boolean,
        check: suspend (DayPhotoLane, MediaStoreDayGallery, AtomicInteger) -> Unit,
    ) {
        val platform = AndroidSourceAccess(context)
        assertEquals(fullImages, context.checkSelfPermission(READ_MEDIA_IMAGES) == PERMISSION_GRANTED)
        assertTrue(context.checkSelfPermission(READ_MEDIA_VISUAL_USER_SELECTED) != PERMISSION_GRANTED)
        assertEquals(PERMISSION_GRANTED, context.checkSelfPermission(READ_CALENDAR))
        assertEquals(if (fullImages) SourceAccess.READY else SourceAccess.UNAVAILABLE, platform.check(JournalSource.PHOTOS))
        val store =
            object : SourceConsentStore {
                override suspend fun enabled() = setOf(JournalSource.PHOTOS, JournalSource.CALENDAR)

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) = error("App opt-ins must not change")
            }
        SourceConsentGate.open(store, platform::check).use { gate ->
            gate.setForeground(true)
            var calendarAvailable = false
            CalendarController(gate, AndroidCalendarProvider(media)).visibleCalendars {
                calendarAvailable = it is CalendarResult.Available<*>
            }
            assertTrue(calendarAvailable)
            val queries = AtomicInteger()
            val provider =
                object : ContentProvider() {
                    override fun onCreate() = true

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        args: Bundle?,
                        signal: CancellationSignal?,
                    ): Cursor? {
                        queries.incrementAndGet()
                        return media.query(uri, projection, args, signal)
                    }

                    override fun query(
                        uri: Uri,
                        projection: Array<out String>?,
                        where: String?,
                        args: Array<out String>?,
                        order: String?,
                    ) = error("Unexpected legacy query")

                    override fun getType(uri: Uri): String? = null

                    override fun insert(
                        uri: Uri,
                        values: ContentValues?,
                    ): Uri? = error("Unexpected write")

                    override fun delete(
                        uri: Uri,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ) = error("Unexpected delete")

                    override fun update(
                        uri: Uri,
                        values: ContentValues?,
                        selection: String?,
                        selectionArgs: Array<out String>?,
                    ) = error("Unexpected update")
                }
            val counted =
                object : ContextWrapper(context) {
                    private val resolver = ContentResolver.wrap(provider)

                    override fun getApplicationContext(): Context = this

                    override fun getContentResolver(): ContentResolver = resolver
                }
            val timeline = DayTimelineLanes(DayTimeline.open(taken.atOffset(ZoneOffset.UTC).toLocalDate(), ZoneOffset.UTC))
            val gallery = MediaStoreDayGallery(counted, gate)
            val lane = DayPhotoLane(timeline, gallery.status().revision)
            lane.load(gallery, after = null, isCurrent = { true })
            check(lane, gallery, queries)
        }
    }

    private fun insertPhoto(): Uri {
        val jpeg = File.createTempFile("k47-stock-grant", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            try {
                jpeg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(jpeg).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2011:02:03 12:00:00")
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                saveAttributes()
            }
            val uri =
                checkNotNull(
                    media.insert(
                        Media.getContentUri(volume),
                        ContentValues().apply {
                            put(Media.DISPLAY_NAME, "kladde-k47-stock-${UUID.randomUUID()}.jpg")
                            put(Media.MIME_TYPE, "image/jpeg")
                            put(Media.RELATIVE_PATH, "Pictures/KladdeSynthetic")
                            put(Media.DATE_TAKEN, taken.toEpochMilli())
                            put(Media.IS_PENDING, 1)
                        },
                    ),
                )
            try {
                checkNotNull(media.openOutputStream(uri)).use { out -> jpeg.inputStream().use { it.copyTo(out) } }
                check(
                    media.update(
                        uri,
                        ContentValues().apply {
                            put(Media.IS_PENDING, 0)
                            put(Media.DATE_TAKEN, taken.toEpochMilli())
                        },
                        null,
                        null,
                    ) == 1,
                )
                return uri
            } catch (failure: Throwable) {
                media.delete(uri, null, null)
                throw failure
            }
        } finally {
            jpeg.delete()
        }
    }
}
