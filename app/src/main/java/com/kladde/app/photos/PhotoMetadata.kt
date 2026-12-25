package com.kladde.app.photos

import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.EntryMoment
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.roundToInt

internal enum class PhotoMetadataField { TIME, PLACE }

internal data class PhotoMetadata(
    val moment: EntryMoment?,
    val place: DraftPlace?,
    val momentUsesFallbackZone: Boolean = false,
)

internal fun mergePhotoMetadata(
    existing: PhotoMetadata?,
    incoming: PhotoMetadata,
): PhotoMetadata =
    if (existing == null) {
        incoming
    } else {
        PhotoMetadata(
            moment = existing.moment ?: incoming.moment,
            place = existing.place ?: incoming.place,
            momentUsesFallbackZone = if (existing.moment != null) existing.momentUsesFallbackZone else incoming.momentUsesFallbackZone,
        )
    }

private val captureDate =
    DateTimeFormatter
        .ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)
private val captureOffset = Regex("[+-][0-9]{2}:[0-9]{2}")
private const val UNKNOWN_EXIF_OFFSET = "   :  "

internal fun String?.isMissingPhotoOffset(): Boolean = isNullOrBlank() || this == UNKNOWN_EXIF_OFFSET

internal fun photoMoment(
    date: String?,
    offset: String?,
    fallbackZone: ZoneId,
): EntryMoment? {
    if (date == null) return null
    return try {
        val local = LocalDateTime.parse(date, captureDate)
        if (local.year !in 1..9999) return null
        if (offset.isMissingPhotoOffset()) {
            EntryMoment.fromLocal(local.toLocalDate(), local.toLocalTime(), fallbackZone)
        } else {
            if (offset == null || (offset != "Z" && !captureOffset.matches(offset))) return null
            val zone = ZoneOffset.of(offset)
            EntryMoment.fromInstant(local.toInstant(zone), zone)
        }
    } catch (_: DateTimeException) {
        null
    }
}

internal fun photoPlace(
    latitude: Double,
    longitude: Double,
): DraftPlace? {
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
    return DraftPlace((latitude * 1e7).roundToInt(), (longitude * 1e7).roundToInt(), PlaceSource.PHOTO.code)
}
