package com.kladde.app.settings

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

private const val AVATAR_EDGE = 512

internal suspend fun MediaRepository.importOwnerPhoto(
    resolver: ContentResolver,
    uri: Uri,
) = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val source = ImageDecoder.createSource(resolver, uri)
    val image =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > AVATAR_EDGE) {
                val scale = AVATAR_EDGE.toDouble() / largest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    val edge = minOf(image.width, image.height)
    val cropped = Bitmap.createBitmap(image, (image.width - edge) / 2, (image.height - edge) / 2, edge, edge)
    val bytes =
        try {
            ByteArrayOutputStream().use {
                check(cropped.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            if (cropped !== image) cropped.recycle()
            image.recycle()
        }
    currentCoroutineContext().ensureActive()
    importImage(MediaOwner.Profile, bytes.inputStream(), edge, edge, "image/png")
}

internal suspend fun MediaRepository.decodeAvatarBitmap(avatarId: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        val cacheKey = "a:$avatarId@$AVATAR_EDGE"
        bitmaps.get(cacheKey)?.let { return@withContext it }
        try {
            val ready = openMedia(avatarId) as? MediaReadResult.Ready ?: return@withContext null
            val bitmap =
                ready.stream.use { stream ->
                    if (ready.byteCount !in 1L..8_388_608L) return@use null
                    val payload = ByteArray(ready.byteCount.toInt())
                    var count = 0
                    while (count < payload.size) {
                        currentCoroutineContext().ensureActive()
                        val length = stream.read(payload, count, payload.size - count)
                        if (length <= 0) return@use null
                        count += length
                    }
                    if (stream.read() != -1) return@use null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(payload, 0, payload.size, bounds)
                    val length = maxOf(bounds.outWidth, bounds.outHeight)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || length > 24_576) return@use null
                    val sample = generateSequence(1) { it * 2 }.first { length / it <= AVATAR_EDGE }
                    BitmapFactory
                        .decodeByteArray(
                            payload,
                            0,
                            payload.size,
                            BitmapFactory.Options().apply { inSampleSize = sample },
                        )?.asImageBitmap()
                }
            if (bitmap != null) {
                currentCoroutineContext().ensureActive()
                bitmaps.put(cacheKey, bitmap)
            }
            bitmap
        } catch (_: IOException) {
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            null
        }
    }

@Composable
internal fun ownerAvatar(
    media: MediaRepository,
    avatarId: String?,
): State<ImageBitmap?> =
    key(media, avatarId) {
        val cached = if (avatarId != null) media.bitmaps.get("a:$avatarId@$AVATAR_EDGE") else null
        produceState(initialValue = cached) {
            if (avatarId != null && value == null) {
                value = media.decodeAvatarBitmap(avatarId)
            }
        }
    }
