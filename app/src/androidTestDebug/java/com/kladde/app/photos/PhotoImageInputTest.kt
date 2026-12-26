package com.kladde.app.photos

import android.content.Context
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class PhotoImageInputTest {
    @Test
    fun embeddedOrientationSetsDisplayDimensions() {
        val jpeg =
            Base64.getDecoder().decode(
                "/9j/4AAQSkZJRgABAQAAAQABAAD/4QDaRXhpZgAATU0AKgAAAAgAAwESAAMAAAABAAYAAIdpAAQAAAABAAAAMoglAAQAAAABAAAA" +
                    "bAAAAAAAApADAAIAAAAUAAAAUJARAAIAAAAHAAAAZAAAAAAyMDI0OjExOjE3IDEzOjE1OjAwACswNTozMAAAAAQAAQACAAAAAk4A" +
                    "AAAAAgAFAAAAAwAAAKIAAwACAAAAAkUAAAAABAAFAAAAAwAAALoAAAAAAAAAHAAAAAEAAAAmAAAAAQAAAAAAAAABAAAATQAAAAEA" +
                    "AAAMAAAAAQAAAAAAAAAB/9sAQwAIBgYHBgUIBwcHCQkICgwUDQwLCwwZEhMPFB0aHx4dGhwcICQuJyAiLCMcHCg3KSwwMTQ0NB8n" +
                    "OT04MjwuMzQy/9sAQwEJCQkMCwwYDQ0YMiEcITIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIy" +
                    "MjIy/8AAEQgABAAIAwEiAAIRAQMRAf/EABUAAQEAAAAAAAAAAAAAAAAAAAAG/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/EABQBAQAA" +
                    "AAAAAAAAAAAAAAAAAAb/xAAUEQEAAAAAAAAAAAAAAAAAAAAA/9oADAMBAAIRAxEAPwCKAGg9/9k=",
            )
        assertEquals(PhotoImage(4, 8, "image/jpeg"), inspectPhoto(jpeg, jpeg.size).use { it.image })
    }

    @Test
    fun mixedExifKeepsFirstCoordinatesAndPromptsForTimeWithoutOffset() {
        val fallback = ZoneId.of("America/New_York")
        val gpsOnly = exifJpeg { setLatLong(28.5, 77.2) }
        val timeOnly = exifJpeg { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:10:31 21:15:00") }
        val mixed =
            mergePhotoMetadata(
                readAllPhotoMetadata(gpsOnly, gpsOnly.size, fallback),
                readAllPhotoMetadata(timeOnly, timeOnly.size, fallback),
            )
        val knownOffset =
            exifJpeg {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:10:31 21:15:00")
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+05:30")
            }
        assertEquals("America/New_York", mixed.moment?.zoneId)
        assertEquals("2026-10-31", mixed.moment?.localDay)
        assertEquals(1275, mixed.moment?.minute)
        assertEquals(true, mixed.momentUsesFallbackZone)
        assertEquals(285_000_000, mixed.place?.latE7)
        assertEquals(772_000_000, mixed.place?.lonE7)
        val precise = readAllPhotoMetadata(knownOffset, knownOffset.size, fallback)
        assertEquals("+05:30", precise.moment?.zoneId)
        assertEquals(false, precise.momentUsesFallbackZone)
    }

    private fun exifJpeg(write: ExifInterface.() -> Unit): ByteArray {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("placement-exif-", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(4, 8, Bitmap.Config.ARGB_8888)
        return try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            ExifInterface(file).apply(write).saveAttributes()
            file.readBytes()
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    @Test
    fun readablePngWithoutExifHasPixelsButNoTimeOrPlace() {
        val bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
        val png =
            try {
                ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    output.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        assertEquals(PhotoImage(2, 1, "image/png"), inspectPhoto(png, png.size).use { it.image })
        for (field in PhotoMetadataField.entries) {
            assertEquals(
                PhotoMetadata(null, null),
                png.inputStream().use {
                    readPhotoMetadata(it, field, ZoneOffset.UTC)
                },
            )
        }
    }
}
