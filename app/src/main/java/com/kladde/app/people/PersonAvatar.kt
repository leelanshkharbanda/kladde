package com.kladde.app.people

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal const val PERSON_AVATAR_OUTPUT_EDGE = 512
internal const val PERSON_AVATAR_SOURCE_MAX_EDGE = 1024

internal data class AvatarCropTransform(
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val rotationQuarterTurns: Int = 0,
) {
    fun normalized(): AvatarCropTransform =
        AvatarCropTransform(
            zoom = if (zoom.isFinite()) zoom.coerceIn(1f, 4f) else 1f,
            panX = if (panX.isFinite()) panX.coerceIn(-1f, 1f) else 0f,
            panY = if (panY.isFinite()) panY.coerceIn(-1f, 1f) else 0f,
            rotationQuarterTurns = Math.floorMod(rotationQuarterTurns, 4),
        )

    fun rotatedClockwise(): AvatarCropTransform = copy(rotationQuarterTurns = Math.floorMod(rotationQuarterTurns + 1, 4))
}

internal data class CropRect(
    val left: Int,
    val top: Int,
    val size: Int,
)

internal fun rotatedDimensions(
    width: Int,
    height: Int,
    quarterTurns: Int,
): Pair<Int, Int> {
    require(width > 0 && height > 0) { "Dimensions must be positive" }
    return if (Math.floorMod(quarterTurns, 2) == 1) height to width else width to height
}

internal fun computeAvatarCropRect(
    width: Int,
    height: Int,
    transform: AvatarCropTransform,
): CropRect {
    require(width > 0 && height > 0) { "Dimensions must be positive" }
    val normalized = transform.normalized()
    val baseEdge = minOf(width, height)
    val cropSize = (baseEdge / normalized.zoom).roundToInt().coerceIn(1, baseEdge)
    val maxLeft = width - cropSize
    val maxTop = height - cropSize
    val left = ((maxLeft / 2f) * (1f + normalized.panX)).roundToInt().coerceIn(0, maxLeft)
    val top = ((maxTop / 2f) * (1f + normalized.panY)).roundToInt().coerceIn(0, maxTop)
    return CropRect(left, top, cropSize)
}

internal suspend fun decodeAvatarSource(
    resolver: ContentResolver,
    uri: Uri,
    maxSourceEdge: Int = PERSON_AVATAR_SOURCE_MAX_EDGE,
): Bitmap =
    withContext(Dispatchers.IO) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val source = ImageDecoder.createSource(resolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > maxSourceEdge) {
                val scale = maxSourceEdge.toDouble() / largest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

internal data class EncodedAvatar(
    val bytes: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
)

internal fun renderCroppedAvatarPng(
    source: Bitmap,
    transform: AvatarCropTransform,
    outputEdge: Int = PERSON_AVATAR_OUTPUT_EDGE,
): EncodedAvatar {
    val normalized = transform.normalized()
    val rotated =
        if (normalized.rotationQuarterTurns == 0) {
            source
        } else {
            val matrix = Matrix().apply { postRotate(normalized.rotationQuarterTurns * 90f) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }
    var cropped: Bitmap? = null
    var scaled: Bitmap? = null
    return try {
        val rect = computeAvatarCropRect(rotated.width, rotated.height, normalized)
        val square = Bitmap.createBitmap(rotated, rect.left, rect.top, rect.size, rect.size)
        cropped = square
        val targetEdge = minOf(rect.size, outputEdge).coerceAtLeast(1)
        val finalBitmap =
            if (square.width > targetEdge) {
                Bitmap.createScaledBitmap(square, targetEdge, targetEdge, true).also { scaled = it }
            } else {
                square
            }
        val bytes =
            ByteArrayOutputStream().use {
                check(finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        EncodedAvatar(bytes, finalBitmap.width, finalBitmap.height)
    } finally {
        if (scaled != null && scaled !== cropped) scaled?.recycle()
        if (cropped != null && cropped !== rotated && cropped !== source) cropped?.recycle()
        if (rotated !== source) rotated.recycle()
    }
}
