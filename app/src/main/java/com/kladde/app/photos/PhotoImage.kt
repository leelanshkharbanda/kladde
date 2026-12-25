package com.kladde.app.photos

import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId

internal data class PhotoImage(
    val width: Int,
    val height: Int,
    val mime: String,
)

internal class InvalidPhotoException : IOException("Invalid or unsupported photo")

internal fun inspectPhoto(
    bytes: ByteArray,
    size: Int,
): PhotoImage {
    if (size == 0) throw InvalidPhotoException()
    val source = ImageDecoder.createSource(bytes, 0, size)
    lateinit var image: PhotoImage
    try {
        ImageDecoder
            .decodeBitmap(source) { decoder, header, _ ->
                val (width, height) = header.size.let { it.width to it.height }
                if (width !in 1..20_000 || height !in 1..20_000 || width.toLong() * height > 64_000_000L) {
                    throw InvalidPhotoException()
                }
                image = PhotoImage(width, height, header.mimeType)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(validationSampleSize(width, height))
                decoder.setOnPartialImageListener { false }
            }.recycle()
    } catch (_: IOException) {
        throw InvalidPhotoException()
    }
    return image
}

internal fun validationSampleSize(
    width: Int,
    height: Int,
): Int = ((maxOf(width, height) - 1) / 512) + 1

internal fun readPhotoMetadata(
    input: InputStream,
    field: PhotoMetadataField,
    fallbackZone: ZoneId,
): PhotoMetadata {
    val exif =
        try {
            ExifInterface(input)
        } catch (_: IOException) {
            return PhotoMetadata(null, null)
        }
    return when (field) {
        PhotoMetadataField.TIME -> exif.toPhotoMetadata(fallbackZone, includePlace = false)
        PhotoMetadataField.PLACE -> PhotoMetadata(null, exif.latLong?.let { photoPlace(it[0], it[1]) })
    }
}

internal fun readAllPhotoMetadata(
    bytes: ByteArray,
    size: Int,
    fallbackZone: ZoneId,
): PhotoMetadata {
    if (size <= 0 || size > bytes.size) return PhotoMetadata(null, null)
    val exif =
        try {
            bytes.inputStream(0, size).use { ExifInterface(it) }
        } catch (_: IOException) {
            return PhotoMetadata(null, null)
        }
    return exif.toPhotoMetadata(fallbackZone, includePlace = true)
}

private fun ExifInterface.toPhotoMetadata(
    fallbackZone: ZoneId,
    includePlace: Boolean,
): PhotoMetadata {
    val offset = getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
    val moment = photoMoment(getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), offset, fallbackZone)
    return PhotoMetadata(
        moment = moment,
        place = if (includePlace) latLong?.let { photoPlace(it[0], it[1]) } else null,
        momentUsesFallbackZone = moment != null && offset.isMissingPhotoOffset(),
    )
}
