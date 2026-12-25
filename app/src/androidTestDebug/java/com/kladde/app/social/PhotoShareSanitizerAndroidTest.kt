package com.kladde.app.social

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

@RunWith(AndroidJUnit4::class)
class PhotoShareSanitizerAndroidTest {
    @Test
    fun rebuildsOpaquePhotoAsJpegAndDropsAttachedLocationText() {
        val marker = "Synthetic place not for sharing"
        val input = injectLocation(makePng(opaque = true), marker)
        val sanitized = checkNotNull(PhotoShareSanitizer.prepare(input))
        try {
            assertEquals("image/jpeg", sanitized.mime)
            val output = checkNotNull(sanitized.copyBytes())
            assertFalse(output.toString(Charsets.ISO_8859_1).contains(marker))
            val rendered = checkNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
            try {
                assertEquals(16, rendered.width)
                assertEquals(8, rendered.height)
                assertTrue(Color.blue(rendered.getPixel(4, 4)) > Color.red(rendered.getPixel(4, 4)))
                assertTrue(Color.red(rendered.getPixel(12, 4)) > Color.blue(rendered.getPixel(12, 4)))
            } finally {
                rendered.recycle()
            }
        } finally {
            sanitized.clear()
        }
        assertNull(PhotoShareSanitizer.prepare("Synthetic unrelated note".toByteArray()))
    }

    @Test
    fun realCompressionBudgetFailureDoesNotPoisonTheNextPhotoShare() {
        val input = makePng(opaque = true)
        val normal = checkNotNull(PhotoShareSanitizer.prepare(input))
        try {
            assertTrue(normal.size > 128)
            assertNull(PhotoShareSanitizer.prepare(input, maxOutputBytes = 128))
            val next = checkNotNull(PhotoShareSanitizer.prepare(input))
            try {
                assertEquals("image/jpeg", next.mime)
                assertArrayEquals(checkNotNull(normal.copyBytes()), checkNotNull(next.copyBytes()))
            } finally {
                next.clear()
            }
        } finally {
            normal.clear()
        }
    }

    @Test
    fun preservesAlphaChannelAsPngAndDropsMetadata() {
        val marker = "Synthetic hidden alpha metadata"
        val input = injectLocation(makePng(opaque = false), marker)
        val sanitized = checkNotNull(PhotoShareSanitizer.prepare(input))
        try {
            assertEquals("image/png", sanitized.mime)
            val output = checkNotNull(sanitized.copyBytes())
            assertFalse(output.toString(Charsets.ISO_8859_1).contains(marker))
            val rendered = checkNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
            try {
                assertEquals(0x80, Color.alpha(rendered.getPixel(4, 4)))
                assertEquals(0xff, Color.alpha(rendered.getPixel(12, 4)))
            } finally {
                rendered.recycle()
            }
        } finally {
            sanitized.clear()
        }
    }

    @Test
    fun normalizesTheRecordedOrientationBeforeDroppingMetadata() {
        val jpeg =
            ByteArrayOutputStream().use { output ->
                val pixels = IntArray(16 * 8) { if (it % 16 < 8) Color.RED else Color.BLUE }
                val original = Bitmap.createBitmap(pixels, 16, 8, Bitmap.Config.ARGB_8888)
                try {
                    check(original.compress(Bitmap.CompressFormat.JPEG, 100, output))
                    output.toByteArray()
                } finally {
                    original.recycle()
                }
            }
        val tiff =
            ByteBuffer
                .allocate(26)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(byteArrayOf(0x49, 0x49))
                .putShort(42)
                .putInt(8)
                .putShort(1)
                .putShort(0x0112)
                .putShort(3)
                .putInt(1)
                .putShort(6)
                .putShort(0)
                .putInt(0)
                .array()
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff
        val segment =
            ByteBuffer
                .allocate(exif.size + 4)
                .put(0xff.toByte())
                .put(0xe1.toByte())
                .putShort((exif.size + 2).toShort())
                .put(exif)
                .array()
        val oriented = jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size)

        val sanitized = checkNotNull(PhotoShareSanitizer.prepare(oriented))
        try {
            assertEquals("image/jpeg", sanitized.mime)
            val output = checkNotNull(sanitized.copyBytes())
            val displayed = checkNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
            try {
                assertEquals(8, displayed.width)
                assertEquals(16, displayed.height)
                assertTrue(Color.red(displayed.getPixel(4, 2)) > Color.blue(displayed.getPixel(4, 2)))
                assertTrue(Color.blue(displayed.getPixel(4, 13)) > Color.red(displayed.getPixel(4, 13)))
            } finally {
                displayed.recycle()
            }
        } finally {
            sanitized.clear()
        }
    }

    private fun makePng(opaque: Boolean): ByteArray =
        ByteArrayOutputStream().use { output ->
            val first = if (opaque) Color.BLUE else Color.argb(0x80, 0x44, 0x55, 0x66)
            val pixels = IntArray(16 * 8) { if (it % 16 < 8) first else Color.RED }
            val bitmap = Bitmap.createBitmap(pixels, 16, 8, Bitmap.Config.ARGB_8888)
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

    private fun injectLocation(
        png: ByteArray,
        marker: String,
    ): ByteArray {
        val value = "tEXtLocation\u0000$marker".toByteArray()
        val crc = CRC32().apply { update(value) }
        val chunk =
            ByteBuffer
                .allocate(value.size + 8)
                .putInt(value.size - 4)
                .put(value)
                .putInt(crc.value.toInt())
                .array()
        return png.copyOfRange(0, 33) + chunk + png.copyOfRange(33, png.size)
    }
}
