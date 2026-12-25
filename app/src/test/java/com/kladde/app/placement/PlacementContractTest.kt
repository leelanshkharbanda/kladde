package com.kladde.app.placement

import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.photos.PhotoMetadata
import com.kladde.app.photos.photoMoment
import com.kladde.app.photos.resolvePhotoMetadata
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class PlacementContractTest {
    private val draft =
        JournalDraft(
            DraftStamp(DraftId("synthetic-draft"), 4, listOf("synthetic-media")),
            DraftPayload(
                EntryMoment(1_782_878_370_000, "America/New_York", -14_400, "2026-06-30", 1439),
                body = "An unfinished post",
            ),
        )

    @Test
    fun largeTwelveHourInputDistinguishesNoonMidnightAndInvalidTime() {
        val midnight = TwelveHourInput.from(LocalTime.MIDNIGHT)
        assertEquals(TwelveHourInput("12", "00", false), midnight)
        assertEquals(LocalTime.MIDNIGHT, midnight.toTimeOrNull())
        assertEquals(LocalTime.NOON, midnight.copy(pm = true).toTimeOrNull())
        assertEquals(LocalTime.of(23, 59), TwelveHourInput("11", "59", true).toTimeOrNull())
        assertEquals(TwelveHourInput("1", "07", true), TwelveHourInput.from(LocalTime.of(13, 7)))
        assertNull(midnight.copy(hour = "").toTimeOrNull())
        assertNull(midnight.copy(hour = "00").toTimeOrNull())
        assertNull(midnight.copy(hour = "13").toTimeOrNull())
        assertNull(midnight.copy(minute = "60").toTimeOrNull())
    }

    @Test
    fun changingDateAndTimeUsesTheRecordedZoneAndCopiesAllFiveMomentValues() {
        val placement = TimePlacement(draft)
        assertEquals(LocalDate.parse("2026-06-30"), placement.day)
        assertEquals(LocalTime.parse("23:59"), placement.time)
        val change = placement.pick("2026-07-01", "00:00")
        assertEquals(
            EntryMoment(1_782_878_400_000, "America/New_York", -14_400, "2026-07-01", 0),
            change.moment,
        )
        val result = checkNotNull(change.applyTo(draft))
        assertEquals("An unfinished post", result.body)
        assertEquals("2026-06-30", draft.payload.moment.localDay)
        assertEquals("2026-07-01", result.moment.localDay)
    }

    @Test
    fun aSkippedTimeRequiresASecondSelectionAndOverlapRetainsEitherChosenOffset() {
        val placement = TimePlacement(draft)
        val skipped = placement.select(LocalDate.parse("2026-03-08"), LocalTime.parse("02:30"))
        assertEquals(TimeChoice.Gap(LocalDateTime.parse("2026-03-08T03:00")), skipped)
        assertEquals(-14_400, placement.pick("2026-03-08", "03:00").moment.offsetSec)

        val fall = LocalDate.parse("2026-11-01")
        val halfPastOne = LocalTime.parse("01:30")
        val early = ZoneOffset.ofHours(-4)
        val late = ZoneOffset.ofHours(-5)
        assertEquals(TimeChoice.Overlap(listOf(early, late)), placement.select(fall, halfPastOne))
        val earlyMoment = (placement.select(fall, halfPastOne, early) as TimeChoice.Ready).change.moment
        val lateMoment = (placement.select(fall, halfPastOne, late) as TimeChoice.Ready).change.moment
        assertEquals(
            listOf(Instant.parse("2026-11-01T05:30:00Z"), Instant.parse("2026-11-01T06:30:00Z")),
            listOf(earlyMoment, lateMoment).map { Instant.ofEpochMilli(it.occurredMs) },
        )
        assertEquals(listOf(-14_400, -18_000), listOf(earlyMoment.offsetSec, lateMoment.offsetSec))
        assertEquals(listOf(90, 90), listOf(earlyMoment.minute, lateMoment.minute))
        val reopened = TimePlacement(draft.copy(payload = draft.payload.copy(moment = lateMoment)))
        assertEquals(lateMoment, reopened.pick("2026-11-01", "01:30").moment)
    }

    @Test
    fun acceptingUnchangedDisplayedMinutePreservesSecondsAndHistoricalOffset() {
        val original =
            EntryMoment(
                Instant.parse("2026-07-01T04:00:42Z").toEpochMilli(),
                ZoneId.of("America/New_York").id,
                -18_000,
                "2026-06-30",
                1380,
            )
        val placement = TimePlacement(draft.copy(payload = draft.payload.copy(moment = original)))
        assertEquals(LocalTime.of(23, 0), placement.time)
        assertEquals(original, placement.pick("2026-06-30", "23:00").moment)
    }

    @Test
    fun manualPlaceKeepsLabelCoordinatesAndAccuracyIndependent() {
        assertEquals(
            DraftPlace(null, null, "manual", "Station"),
            (ManualPlace.resolve("  Station ", "", "") as ManualPlace.Ready).place,
        )
        assertEquals(
            DraftPlace(12_345_678, -1_800_000_000, "manual"),
            (ManualPlace.resolve("", "1,23456775", "-180", ',') as ManualPlace.Ready).place,
        )
        assertEquals(DraftPlace(0, 0, "manual"), (ManualPlace.resolve("", "0", "0") as ManualPlace.Ready).place)
        assertEquals(ManualPlace.Empty, ManualPlace.resolve(" ", "", ""))
        assertEquals(ManualPlace.MissingCoordinate, ManualPlace.resolve("Station", "0", ""))
        assertEquals(ManualPlace.InvalidLatitude, ManualPlace.resolve("", "90.00000001", "0"))
        assertEquals(ManualPlace.InvalidLongitude, ManualPlace.resolve("Station", "0", "NaN"))
        assertThrows(IllegalArgumentException::class.java) { DraftPlace(null, 12, "manual", "Station") }
        assertThrows(IllegalArgumentException::class.java) { DraftPlace(null, null, "manual", "Station", 0f) }
    }

    @Test
    fun cancellationDoesNotMutateAndAConfirmedChangeCannotReplayAgainstANewerStamp() {
        val staged = TimePlacement(draft).pick("2026-07-01", "15:02")
        assertEquals("2026-06-30", draft.payload.moment.localDay)
        val typingArrived = draft.copy(stamp = draft.stamp.copy(revision = 5))
        val photoArrived = draft.copy(stamp = draft.stamp.copy(mediaIds = listOf("new-media")))
        assertNull(staged.applyTo(typingArrived))
        assertNull(staged.applyTo(photoArrived))
        assertEquals(902, staged.applyTo(draft)?.moment?.minute)
    }

    @Test
    fun manualClearSurvivesLaterPhotoSuggestionsWhileUnchangedTimeCanStillUseAPhoto() {
        val coordinates = DraftPlace(280_000_000, 770_000_000, "photo")
        val photoTime = EntryMoment.fromInstant(Instant.parse("2026-07-04T12:00:00Z"), ZoneOffset.UTC)
        val imported = draft.copy(payload = draft.payload.withPhotoSuggestions(null, coordinates))
        assertEquals(coordinates, imported.payload.place)
        val cleared = checkNotNull(PlacementChange.Place(imported.stamp, null).applyTo(imported))
        val restored = Json.decodeFromString(DraftPayload.serializer(), Json.encodeToString(DraftPayload.serializer(), cleared))
        val proposed = restored.withPhotoSuggestions(photoTime, coordinates)
        assertNull(proposed.place)
        assertEquals("2026-07-04", proposed.moment.localDay)

        val manualTime = checkNotNull(TimePlacement(draft).pick("2026-07-05", "14:00").applyTo(draft))
        val edited = manualTime.withPhotoSuggestions(photoTime, coordinates)
        assertEquals("2026-07-05", edited.moment.localDay)
        assertEquals(coordinates, edited.place)
    }

    @Test
    fun aBackdatedLabelOnlyPlaceRoundTripsWithoutRestoringPhotoCoordinates() {
        val photoPlace = DraftPlace(280_000_000, 770_000_000, "photo")
        val withPhoto = draft.copy(payload = draft.payload.copy(place = photoPlace))
        val resolved =
            resolveWallTime(
                draft.payload.moment,
                LocalDate.parse("2026-05-31"),
                LocalTime.MIDNIGHT,
                ZoneId.of("Asia/Kolkata"),
                chosenOffset = null,
            ) as WallTime.Ready
        val label = (ManualPlace.resolve("  Station  ", "", "") as ManualPlace.Ready).place
        val change = checkNotNull(PlacementEdit(resolved.moment, PlaceDecision.Set(label)).at(withPhoto.stamp))
        val saved = checkNotNull(change.applyTo(withPhoto))
        val reopened = Json.decodeFromString(DraftPayload.serializer(), Json.encodeToString(DraftPayload.serializer(), saved))
        val laterPhoto = reopened.withPhotoSuggestions(draft.payload.moment, photoPlace)
        assertEquals(DraftPlace(null, null, "manual", "Station"), laterPhoto.place)
        assertEquals(
            EntryMoment(
                Instant.parse("2026-05-30T18:30:00Z").toEpochMilli(),
                "Asia/Kolkata",
                19_800,
                "2026-05-31",
                0,
            ),
            laterPhoto.moment,
        )
        assertEquals("An unfinished post", laterPhoto.body)
    }

    @Test
    fun choosingTheLaterFoldAndClearingPlaceSurviveAPhotoFromAnotherCivilDay() {
        val ny = ZoneId.of("America/New_York")
        val earlyFoldPhoto = EntryMoment.fromInstant(Instant.parse("2026-11-01T05:30:00Z"), ny)
        val imported =
            draft.copy(
                payload = draft.payload.withPhotoSuggestions(earlyFoldPhoto, DraftPlace(1, 2, "photo")),
            )

        val time = TimePlacement(imported)
        val choice = time.select(time.day, time.time, ZoneOffset.ofHours(-5)) as TimeChoice.Ready
        val confirmed =
            PlacementEdit(choice.change.moment, PlaceDecision.Set(null))
                .at(imported.stamp) as PlacementChange.Both
        assertNull(confirmed.applyTo(imported.copy(stamp = imported.stamp.copy(revision = 5))))

        val saved = checkNotNull(confirmed.applyTo(imported))
        val restored = Json.decodeFromString(DraftPayload.serializer(), Json.encodeToString(DraftPayload.serializer(), saved))
        val nextPhoto =
            EntryMoment.fromInstant(
                Instant.parse("2026-11-01T12:00:00Z"),
                ZoneOffset.ofHours(14),
            )
        assertEquals("2026-11-02", nextPhoto.localDay)
        val after = restored.withPhotoSuggestions(nextPhoto, DraftPlace(3, 4, "photo"))
        assertEquals(
            EntryMoment(
                Instant.parse("2026-11-01T06:30:00Z").toEpochMilli(),
                ny.id,
                -18_000,
                "2026-11-01",
                90,
            ),
            after.moment,
        )
        assertNull(after.place)
        assertEquals(saved, after)
        assertEquals(draft.payload.body, after.body)
    }

    @Test
    fun dateOnlyMoveKeepsRecordedSecondsWhileAnExplicitClockPickUsesMinutes() {
        val ny = ZoneId.of("America/New_York")
        val original = EntryMoment.fromInstant(Instant.parse("2026-11-01T06:30:42.123Z"), ny)
        val late = ZoneOffset.ofHours(-5)
        val early = ZoneOffset.ofHours(-4)
        val nextFold = LocalDate.parse("2025-11-02")

        assertEquals(WallTime.Ready(original), original.resolveSavedDay(LocalDate.parse(original.localDay)))
        assertEquals(WallTime.Overlap(listOf(early, late)), original.resolveSavedDay(nextFold))
        val moved = (original.resolveSavedDay(nextFold, late) as WallTime.Ready).moment
        val picked = (resolveWallTime(original, nextFold, LocalTime.of(1, 30), ny, late) as WallTime.Ready).moment
        assertEquals(Instant.parse("2025-11-02T06:30:42.123Z"), Instant.ofEpochMilli(moved.occurredMs))
        assertEquals(Instant.parse("2025-11-02T06:30:00Z"), Instant.ofEpochMilli(picked.occurredMs))
        assertEquals(picked.copy(occurredMs = moved.occurredMs), moved)
        assertNull(original.resolveSavedDay(LocalDate.parse("2026-11-02"), early))
        assertEquals(WallTime.InvalidDate, original.resolveSavedDay(LocalDate.of(10_000, 1, 1)))
    }

    @Test
    fun versionOneDraftWithoutPlacementFlagsCanStillRecover() {
        val v1 = """{"moment":{"occurredMs":0,"zoneId":"Z","offsetSec":0,"localDay":"1970-01-01","minute":0},
            "place":{"latE7":28,"lonE7":77,"source":"photo"}}"""
        val restored = Json.decodeFromString(DraftPayload.serializer(), v1)
        assertEquals(DraftPlace(28, 77, "photo"), restored.place)
        assertEquals(
            DraftPlace(10, 20, "photo"),
            restored.withPhotoSuggestions(null, DraftPlace(10, 20, "photo")).place,
        )
    }

    @Test
    fun approximateClassificationAndCoordinateFormattingFollowSourceAndAccuracy() {
        val coarseDevice = DraftPlace(525_200_000, 134_050_000, "device", accuracyM = 250f)
        val noAccuracyDevice = DraftPlace(525_200_000, 134_050_000, "device", accuracyM = null)
        val preciseDevice = DraftPlace(525_200_000, 134_050_000, "device", accuracyM = 15f)
        val manual = DraftPlace(525_200_000, 134_050_000, "manual", label = "Atrium")
        val photo = DraftPlace(525_200_000, 134_050_000, "photo", accuracyM = 500f)

        assertTrue(isApproximatePlace(coarseDevice))
        assertTrue(isApproximatePlace(noAccuracyDevice))
        assertFalse(isApproximatePlace(preciseDevice))
        assertFalse(isApproximatePlace(manual))
        assertFalse(isApproximatePlace(photo))

        assertEquals("52.5200, 13.4050", formatCoordinates(525_200_000, 134_050_000))
        assertNull(formatCoordinates(null, null))
        assertEquals("52.52", formatCoordinateE7(525_200_000))
        assertEquals("Atrium", placeDisplayText(manual))
        assertEquals("52.5200, 13.4050", placeDisplayText(coarseDevice))
    }

    @Test
    fun coarsePermissionNeverDisplaysAnApparentlyPreciseFix() {
        val coarse = checkNotNull(devicePlace(28.5, 77.2, 25f, precisePermission = false))
        val precise = checkNotNull(devicePlace(28.5, 77.2, 25f, precisePermission = true))
        assertEquals(285_000_000, coarse.latE7)
        assertEquals(772_000_000, coarse.lonE7)
        assertNull(coarse.accuracyM)
        assertTrue(isApproximatePlace(coarse))
        assertEquals(25f, precise.accuracyM)
        assertFalse(isApproximatePlace(precise))
        assertNull(devicePlace(Double.NaN, 77.2, 10f, precisePermission = true))
    }

    @Test
    fun photoWithLocationAndNoTimezoneAsksForTimeAndLeavesManualPlaceAlone() {
        val zone = ZoneId.of("America/New_York")
        val photoTimeWithoutOffset = checkNotNull(photoMoment("2026:10:31 21:15:00", null, zone))
        val photoPlace = DraftPlace(407_484_000, -739_857_000, "photo")
        val manualPlace = DraftPlace(null, null, "manual", label = "Library")

        val resolution =
            resolvePhotoMetadata(
                currentMoment = draft.payload.moment,
                currentPlace = manualPlace,
                draftHasExistingContent = false,
                hasPriorPhotos = false,
                autoUsePhotoTimestamp = true,
                extracted = PhotoMetadata(photoTimeWithoutOffset, photoPlace, momentUsesFallbackZone = true),
                manualTime = false,
                manualPlace = true,
            )
        assertNull(resolution.autoApplyMoment)
        assertEquals(photoTimeWithoutOffset, resolution.prompt?.moment)
        assertEquals(true, resolution.prompt?.momentUsesFallbackZone)
        assertNull(resolution.prompt?.place)

        val afterClear =
            resolvePhotoMetadata(
                currentMoment = draft.payload.moment,
                currentPlace = null,
                draftHasExistingContent = false,
                hasPriorPhotos = false,
                autoUsePhotoTimestamp = true,
                extracted = PhotoMetadata(photoTimeWithoutOffset, photoPlace),
                manualTime = true,
                manualPlace = true,
            )
        assertNull(afterClear.autoApplyMoment)
        assertNull(afterClear.prompt)
    }

    private fun TimePlacement.pick(
        day: String,
        time: String,
    ): PlacementChange.Time = (select(LocalDate.parse(day), LocalTime.parse(time)) as TimeChoice.Ready).change
}
