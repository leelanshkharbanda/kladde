package com.kladde.app.social

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import javax.imageio.ImageIO

class SharePngTest {
    @Test
    fun acceptsStaticPngEvenWithMetadataChunksBeforeIdat() {
        val original = twoPixelPng()
        val withMetadata =
            insertAfterHeader(
                original,
                chunk("eXIf", gpsExif()),
                chunk("tEXt", "Location\u0000Synthetic place".toByteArray()),
            )
        assertTrue(SharePng.isStatic(original))
        assertTrue(SharePng.isStatic(withMetadata))
    }

    @Test
    fun rejectsAnimatedPngAndMalformedHeaders() {
        val original = twoPixelPng()
        assertFalse(SharePng.isStatic(insertAfterHeader(original, chunk("acTL", bytes(2, 0)))))
        assertFalse(SharePng.isStatic(insertAfterHeader(original, chunk("fcTL", bytes(0, 1, 1)))))
        assertFalse(SharePng.isStatic(insertAfterHeader(original, chunk("fdAT", bytes(0)))))
        assertFalse(SharePng.isStatic(byteArrayOf(1, 2, 3, 4)))
        assertFalse(SharePng.isStatic(original.copyOf(20)))
        assertFalse(SharePng.isStatic(original.copyOfRange(0, 33)))
    }

    private fun twoPixelPng(): ByteArray {
        val rgb = BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, 0x80445566.toInt())
        rgb.setRGB(1, 0, 0xff112233.toInt())
        return ByteArrayOutputStream().use { output ->
            check(ImageIO.write(rgb, "PNG", output))
            output.toByteArray()
        }
    }

    private fun insertAfterHeader(
        png: ByteArray,
        vararg chunks: ByteArray,
    ): ByteArray = chunks.fold(png.copyOfRange(0, 33), ByteArray::plus) + png.copyOfRange(33, png.size)

    private fun chunk(
        type: String,
        body: ByteArray,
    ): ByteArray {
        val payload = type.toByteArray() + body
        val crc = CRC32().apply { update(payload) }
        return bytes(body.size) + payload + bytes(crc.value.toInt())
    }

    private fun bytes(vararg integers: Int): ByteArray =
        ByteBuffer
            .allocate(4 * integers.size)
            .apply { integers.forEach { putInt(it) } }
            .array()

    private fun gpsExif(): ByteArray =
        ByteBuffer
            .allocate(80)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x4949)
            .putShort(42)
            .putInt(8)
            .putShort(1)
            .putShort(0x8825.toShort())
            .putShort(4)
            .putInt(1)
            .putInt(26)
            .putInt(0)
            .putShort(2)
            .putShort(1)
            .putShort(2)
            .putInt(2)
            .putInt('N'.code)
            .putShort(2)
            .putShort(5)
            .putInt(3)
            .putInt(56)
            .putInt(0)
            .putInt(45)
            .putInt(1)
            .putInt(0)
            .putInt(1)
            .putInt(0)
            .putInt(1)
            .array()
}
