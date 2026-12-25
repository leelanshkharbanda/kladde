package com.kladde.app.social

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.annotation.WorkerThread
import com.kladde.app.database.MediaKind
import com.kladde.app.media.EncryptedMediaStore
import com.kladde.app.media.detectMediaMime
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

internal class SanitizedPhoto(
    bytes: ByteArray,
    val mime: String,
) {
    private var content: ByteArray? = bytes

    val size: Int get() = content?.size ?: 0

    fun copyBytes(): ByteArray? = content?.copyOf()

    fun clear() {
        content?.fill(0)
        content = null
    }
}

internal object PhotoShareSanitizer {
    @WorkerThread
    fun prepare(
        ownedPhoto: ByteArray,
        maxOutputBytes: Int = MAX_OUTPUT_BYTES,
    ): SanitizedPhoto? {
        require(maxOutputBytes in 1..MAX_OUTPUT_BYTES)
        if (ownedPhoto.size.toLong() !in 1..EncryptedMediaStore.limit(MediaKind.IMAGE)) return null
        val mime = detectMediaMime(ownedPhoto, ownedPhoto.size, MediaKind.IMAGE, null) ?: return null
        if (mime == "image/png" && !SharePng.isStatic(ownedPhoto)) return null
        return try {
            BoundedByteBuffer(maxOutputBytes).use { output ->
                val bitmap =
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(ownedPhoto))) { decoder, info, _ ->
                        val size = info.size
                        if (info.isAnimated || size.width <= 0 || size.height <= 0) {
                            throw IOException("Photo cannot be prepared as one static image")
                        }
                        val sampleSize = computeShareSampleSize(size.width, size.height, MAX_SIDE, MAX_PIXELS)
                        if (sampleSize > 1) decoder.setTargetSampleSize(sampleSize)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    }
                val outputMime =
                    try {
                        val preserveAlpha = hasTransparentPixel(bitmap)
                        val format = if (preserveAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        val quality = if (preserveAlpha) 100 else JPEG_QUALITY
                        if (!bitmap.compress(format, quality, output)) {
                            null
                        } else if (preserveAlpha) {
                            "image/png"
                        } else {
                            "image/jpeg"
                        }
                    } finally {
                        bitmap.recycle()
                    }
                outputMime?.let { SanitizedPhoto(output.toByteArray(), it) }
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun hasTransparentPixel(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (pixel in row) {
                if ((pixel ushr 24) != 0xFF) return true
            }
        }
        return false
    }

    private class BoundedByteBuffer(
        private val limit: Int,
    ) : OutputStream() {
        private var bytes = ByteArray(minOf(32 * 1024, limit))
        private var size = 0

        override fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ) {
            makeRoom(length)
            source.copyInto(bytes, size, offset, offset + length)
            size += length
        }

        override fun write(value: Int) {
            makeRoom(1)
            bytes[size++] = value.toByte()
        }

        private fun makeRoom(length: Int) {
            if (length > limit - size) throw IOException("Photo exceeds the share size limit")
            val needed = size + length
            if (needed > bytes.size) {
                val old = bytes
                bytes = old.copyOf(maxOf(needed, minOf(limit, old.size * 2)))
                old.fill(0)
            }
        }

        fun toByteArray(): ByteArray = bytes.copyOf(size)

        override fun close() {
            bytes.fill(0)
            size = 0
        }
    }

    internal const val MAX_SIDE = 8192
    internal const val MAX_PIXELS = 16_000_000L
    private const val MAX_OUTPUT_BYTES = 24 * 1024 * 1024
    private const val JPEG_QUALITY = 90
}
