package com.kladde.app.placement

import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

internal sealed interface PlacementChange {
    val stamp: DraftStamp

    data class Time(
        override val stamp: DraftStamp,
        val moment: EntryMoment,
    ) : PlacementChange

    data class Place(
        override val stamp: DraftStamp,
        val place: DraftPlace?,
    ) : PlacementChange

    data class Both(
        override val stamp: DraftStamp,
        val moment: EntryMoment,
        val place: DraftPlace?,
    ) : PlacementChange

    fun applyTo(draft: JournalDraft): DraftPayload? {
        if (draft.stamp != stamp) return null
        return when (this) {
            is Time -> draft.payload.copy(moment = moment, manualTime = true)
            is Place -> draft.payload.copy(place = place, manualPlace = true)
            is Both -> draft.payload.copy(moment = moment, place = place, manualTime = true, manualPlace = true)
        }
    }
}

internal sealed interface TimeChoice {
    data class Ready(
        val change: PlacementChange.Time,
    ) : TimeChoice

    data class Gap(
        val next: LocalDateTime,
    ) : TimeChoice

    data class Overlap(
        val offsets: List<ZoneOffset>,
    ) : TimeChoice

    data object InvalidDate : TimeChoice
}

internal class TimePlacement(
    draft: JournalDraft,
) {
    private val stamp = draft.stamp
    private val original = draft.payload.moment
    val zone: ZoneId = ZoneId.of(original.zoneId)
    val day: LocalDate = LocalDate.parse(original.localDay)
    val time: LocalTime = LocalTime.ofSecondOfDay(original.minute * 60L)
    val offset: ZoneOffset = ZoneOffset.ofTotalSeconds(original.offsetSec)

    fun select(
        date: LocalDate,
        time: LocalTime,
        chosenOffset: ZoneOffset? = null,
    ): TimeChoice =
        when (val resolved = resolveWallTime(original, date, time, zone, chosenOffset)) {
            is WallTime.Ready -> TimeChoice.Ready(PlacementChange.Time(stamp, resolved.moment))
            is WallTime.Gap -> TimeChoice.Gap(resolved.next)
            is WallTime.Overlap -> TimeChoice.Overlap(resolved.offsets)
            WallTime.InvalidDate -> TimeChoice.InvalidDate
        }
}

internal sealed interface WallTime {
    data class Ready(
        val moment: EntryMoment,
    ) : WallTime

    data class Gap(
        val next: LocalDateTime,
    ) : WallTime

    data class Overlap(
        val offsets: List<ZoneOffset>,
    ) : WallTime

    data object InvalidDate : WallTime
}

internal fun resolveWallTime(
    original: EntryMoment,
    date: LocalDate,
    time: LocalTime,
    zone: ZoneId,
    chosenOffset: ZoneOffset?,
): WallTime {
    val unchanged =
        zone == ZoneId.of(original.zoneId) && date.toString() == original.localDay &&
            time.toSecondOfDay() / 60 == original.minute
    if (unchanged && (chosenOffset == null || chosenOffset.totalSeconds == original.offsetSec)) return WallTime.Ready(original)
    return resolveLocalClock(date, time.truncatedTo(ChronoUnit.MINUTES), zone, chosenOffset)
}

internal fun EntryMoment.resolveSavedDay(
    date: LocalDate,
    chosenOffset: ZoneOffset? = null,
): WallTime? {
    if (date.toString() == localDay) return WallTime.Ready(this)
    val recordedTime =
        Instant
            .ofEpochMilli(occurredMs)
            .atOffset(ZoneOffset.ofTotalSeconds(offsetSec))
            .toLocalTime()
    return resolveLocalClock(date, recordedTime, ZoneId.of(zoneId), chosenOffset).takeUnless {
        it is WallTime.Ready && chosenOffset != null && it.moment.offsetSec != chosenOffset.totalSeconds
    }
}

private fun resolveLocalClock(
    date: LocalDate,
    time: LocalTime,
    zone: ZoneId,
    chosenOffset: ZoneOffset?,
): WallTime {
    if (date.year !in 1..9999) return WallTime.InvalidDate
    val local = date.atTime(time)
    val offsets = zone.rules.getValidOffsets(local)
    if (offsets.isEmpty()) {
        val next = checkNotNull(zone.rules.getTransition(local)).dateTimeAfter
        val minute = next.truncatedTo(ChronoUnit.MINUTES)
        return WallTime.Gap(if (minute == next) minute else minute.plusMinutes(1))
    }
    val selected =
        offsets.singleOrNull() ?: chosenOffset?.takeIf { it in offsets }
            ?: return WallTime.Overlap(offsets)
    return WallTime.Ready(checkNotNull(EntryMoment.fromLocal(local.toLocalDate(), local.toLocalTime(), zone, selected)))
}

internal data class PlacementInput(
    val draft: DraftPayload,
    val stamp: DraftStamp?,
)

internal sealed interface PlaceDecision {
    data object Keep : PlaceDecision

    data class Set(
        val value: DraftPlace?,
    ) : PlaceDecision
}

internal data class PlacementEdit(
    val moment: EntryMoment? = null,
    val place: PlaceDecision = PlaceDecision.Keep,
) {
    val hasChanges get() = moment != null || place is PlaceDecision.Set

    fun at(stamp: DraftStamp): PlacementChange? =
        when (place) {
            PlaceDecision.Keep -> {
                moment?.let { PlacementChange.Time(stamp, it) }
            }

            is PlaceDecision.Set -> {
                if (moment == null) {
                    PlacementChange.Place(stamp, place.value)
                } else {
                    PlacementChange.Both(stamp, moment, place.value)
                }
            }
        }
}

internal sealed interface ManualPlace {
    data class Ready(
        val place: DraftPlace,
    ) : ManualPlace

    data object Empty : ManualPlace

    data object MissingCoordinate : ManualPlace

    data object InvalidLatitude : ManualPlace

    data object InvalidLongitude : ManualPlace

    companion object {
        fun resolve(
            label: String,
            latitude: String,
            longitude: String,
            decimalSeparator: Char = '.',
        ): ManualPlace {
            val text = label.trim().takeIf(String::isNotEmpty)
            if (latitude.isBlank() && longitude.isBlank()) {
                return text?.let { Ready(DraftPlace(null, null, PlaceSource.MANUAL.code, it)) } ?: Empty
            }
            if (latitude.isBlank() || longitude.isBlank()) return MissingCoordinate
            val lat = latitude.degreesE7(90, decimalSeparator) ?: return InvalidLatitude
            val lon = longitude.degreesE7(180, decimalSeparator) ?: return InvalidLongitude
            return Ready(DraftPlace(lat, lon, PlaceSource.MANUAL.code, text))
        }
    }
}

private val decimalDegrees = Regex("[+-]?(?:\\p{Nd}+(?:\\.\\p{Nd}*)?|\\.\\p{Nd}+)")

private fun String.degreesE7(
    maximum: Int,
    decimalSeparator: Char,
): Int? {
    val text = trim().replace(decimalSeparator, '.')
    val value = text.takeIf(decimalDegrees::matches)?.toBigDecimalOrNull() ?: return null
    if (value.abs() > maximum.toBigDecimal()) return null
    return value.movePointRight(7).setScale(0, RoundingMode.HALF_UP).intValueExact()
}

internal fun DraftPayload.withPhotoSuggestions(
    moment: EntryMoment?,
    place: DraftPlace?,
): DraftPayload =
    copy(
        moment = if (manualTime) this.moment else moment ?: this.moment,
        place = if (manualPlace || this.place?.source == PlaceSource.MANUAL.code) this.place else place ?: this.place,
    )

internal const val APPROXIMATE_ACCURACY_METERS = 100f

internal fun devicePlace(
    lat: Double,
    lon: Double,
    accuracyM: Float?,
    precisePermission: Boolean,
): DraftPlace? {
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    val accuracy =
        accuracyM?.takeIf {
            it.isFinite() && it >= 0f && (precisePermission || it >= APPROXIMATE_ACCURACY_METERS)
        }
    return DraftPlace((lat * 1e7).roundToInt(), (lon * 1e7).roundToInt(), PlaceSource.DEVICE.code, accuracyM = accuracy)
}

internal fun isApproximatePlace(
    source: String,
    accuracyM: Float?,
): Boolean = source == PlaceSource.DEVICE.code && (accuracyM == null || accuracyM >= APPROXIMATE_ACCURACY_METERS)

internal fun isApproximatePlace(place: DraftPlace): Boolean = isApproximatePlace(place.source, place.accuracyM)

internal fun formatCoordinateE7(value: Int): String =
    value
        .toBigDecimal()
        .movePointLeft(7)
        .stripTrailingZeros()
        .toPlainString()

internal fun formatCoordinates(
    latE7: Int?,
    lonE7: Int?,
): String? {
    if (latE7 == null || lonE7 == null) return null
    val lat = String.format(java.util.Locale.US, "%.4f", latE7 / 1e7)
    val lon = String.format(java.util.Locale.US, "%.4f", lonE7 / 1e7)
    return "$lat, $lon"
}

internal fun placeDisplayText(place: DraftPlace): String? =
    place.label?.takeIf(String::isNotBlank) ?: formatCoordinates(place.latE7, place.lonE7)
