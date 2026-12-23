package com.kladde.app.links

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal fun previewImageSample(
    width: Int,
    height: Int,
): Int? {
    if (width !in 1..2_048 || height !in 1..2_048 || width * height > 2_500_000) return null
    var sample = 1
    while (maxOf(width, height) / sample > 384) sample *= 2
    return sample
}

internal fun decodePreviewImage(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val sample = previewImageSample(bounds.outWidth, bounds.outHeight) ?: return null
    val opts =
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inScaled = false
        }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
}
