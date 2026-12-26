package com.kladde.app.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

internal const val TIMELINE_PREVIEW_MAX_EDGE = 256
internal const val TIMELINE_PREVIEW_MAX_BYTES = 128 * 1024
internal const val ORIGINAL_THUMBNAIL_MAX_EDGE = 512

internal sealed interface TimelinePreviewSource {
    data class Cached(
        val bitmap: ImageBitmap,
    ) : TimelinePreviewSource

    data class Encoded(
        val objectId: String,
        val ready: MediaReadResult.Ready,
    ) : TimelinePreviewSource
}

internal sealed interface DraftPhotoSource {
    data class Derived(
        val source: TimelinePreviewSource,
    ) : DraftPhotoSource

    data class LegacyCached(
        val bitmap: ImageBitmap,
    ) : DraftPhotoSource

    data class LegacyOriginal(
        val ready: MediaReadResult.Ready,
    ) : DraftPhotoSource

    data object Unavailable : DraftPhotoSource
}

internal fun timelinePreviewCacheKey(objectId: String): String = "timeline:$objectId"

internal fun originalThumbnailCacheKey(
    mediaId: String,
    maxEdge: Int,
): String = "p:$mediaId@$maxEdge"

internal suspend fun writeTimelinePreview(
    media: MediaRepository,
    sourceId: String,
    validated: Bitmap,
) {
    val longest = maxOf(validated.width, validated.height)
    val preview =
        if (longest <= TIMELINE_PREVIEW_MAX_EDGE) {
            validated
        } else {
            Bitmap.createScaledBitmap(
                validated,
                (validated.width.toLong() * TIMELINE_PREVIEW_MAX_EDGE / longest).toInt().coerceAtLeast(1),
                (validated.height.toLong() * TIMELINE_PREVIEW_MAX_EDGE / longest).toInt().coerceAtLeast(1),
                true,
            )
        }
    val bytes = ByteArray(TIMELINE_PREVIEW_MAX_BYTES)
    var size = 0
    try {
        val output =
            object : OutputStream() {
                override fun write(value: Int) {
                    if (size == bytes.size) throw MediaSizeLimitException()
                    bytes[size++] = value.toByte()
                }

                override fun write(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ) {
                    if (length > bytes.size - size) throw MediaSizeLimitException()
                    buffer.copyInto(bytes, size, offset, offset + length)
                    size += length
                }
            }
        if (preview.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, output) && size > 0) {
            currentCoroutineContext().ensureActive()
            media.writeThumbnail(sourceId, bytes.inputStream(0, size), "image/webp")
        }
    } finally {
        bytes.fill(0)
        if (preview !== validated) preview.recycle()
    }
}

internal suspend fun loadTimelinePreview(
    media: MediaRepository,
    entryId: String,
    sourceId: String,
    objectId: String,
): ImageBitmap? =
    withContext(Dispatchers.IO) {
        val source =
            try {
                media.openLinkedThumbnail(entryId, sourceId, objectId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                null
            } catch (_: IllegalStateException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } ?: return@withContext null
        decodeTimelinePreview(media, source)
    }

internal suspend fun decodeTimelinePreview(
    media: MediaRepository,
    source: TimelinePreviewSource,
): ImageBitmap? {
    if (source is TimelinePreviewSource.Cached) return source.bitmap.takeIf { media.isOpen() }
    check(source is TimelinePreviewSource.Encoded)
    return try {
        val ready = source.ready
        val bitmap =
            ready.stream.use { stream ->
                if (ready.byteCount !in 1..TIMELINE_PREVIEW_MAX_BYTES.toLong()) return@use null
                val bytes = ByteArray(ready.byteCount.toInt())
                try {
                    val context = currentCoroutineContext()
                    var offset = 0
                    while (offset < bytes.size) {
                        context.ensureActive()
                        val count = stream.read(bytes, offset, bytes.size - offset)
                        if (count <= 0) return@use null
                        offset += count
                    }
                    if (stream.read() != -1) return@use null
                    context.ensureActive()
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes, 0, bytes.size)) { decoder, header, _ ->
                        if (header.size.width !in 1..TIMELINE_PREVIEW_MAX_EDGE ||
                            header.size.height !in 1..TIMELINE_PREVIEW_MAX_EDGE
                        ) {
                            throw IOException("Oversized preview")
                        }
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setOnPartialImageListener { false }
                    }
                } finally {
                    bytes.fill(0)
                }
            } ?: return null
        try {
            currentCoroutineContext().ensureActive()
        } catch (cancelled: CancellationException) {
            bitmap.recycle()
            throw cancelled
        }
        if (!media.isOpen()) {
            bitmap.recycle()
            return null
        }
        bitmap.asImageBitmap().also { media.bitmaps.put(timelinePreviewCacheKey(source.objectId), it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
