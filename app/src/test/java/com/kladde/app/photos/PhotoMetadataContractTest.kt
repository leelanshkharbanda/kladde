package com.kladde.app.photos

import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.EntryMoment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class PhotoMetadataContractTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test
    fun parsesExifOffsetsIncludingBlankUnknownAndUtcZ() {
        val localDate = LocalDate.of(2026, 7, 15)
        val localTime = LocalTime.of(14, 30, 5)
        val expectedFallback = checkNotNull(EntryMoment.fromLocal(localDate, localTime, berlin))
        val expectedUtc = EntryMoment.fromInstant(localDate.atTime(localTime).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val expectedOffset =
            EntryMoment.fromInstant(
                localDate.atTime(localTime).toInstant(ZoneOffset.of("+05:30")),
                ZoneOffset.of("+05:30"),
            )

        assertEquals(expectedFallback, photoMoment("2026:07:15 14:30:05", null, berlin))
        assertEquals(expectedFallback, photoMoment("2026:07:15 14:30:05", "", berlin))
        assertEquals(expectedFallback, photoMoment("2026:07:15 14:30:05", "   :  ", berlin))
        assertEquals(expectedUtc, photoMoment("2026:07:15 14:30:05", "Z", berlin))
        assertEquals(expectedOffset, photoMoment("2026:07:15 14:30:05", "+05:30", berlin))
    }

    @Test
    fun rejectsMissingOrInvalidDatesAndOffsets() {
        assertNull(photoMoment(null, "+01:00", berlin))
        assertNull(photoMoment("2026:02:30 10:00:00", "+01:00", berlin))
        assertNull(photoMoment("2026:07:15 14:30:05", "+99:00", berlin))
        assertNull(photoMoment("2026:07:15 14:30:05", "UTC", berlin))
    }

    @Test
    fun validatesCoordinateBoundsAndTagsPhotoSource() {
        val place = photoPlace(52.52, 13.405)
        assertNotNull(place)
        assertEquals(PlaceSource.PHOTO.code, place?.source)
        assertEquals(525_200_000, place?.latE7)
        assertEquals(134_050_000, place?.lonE7)

        assertNotNull(photoPlace(-90.0, -180.0))
        assertNotNull(photoPlace(90.0, 180.0))
        assertNull(photoPlace(90.0001, 0.0))
        assertNull(photoPlace(0.0, -180.0001))
    }

    @Test
    fun autoAppliesTimestampOnlyWhenPreferredOnEmptyDraftAndNeverAutoAppliesPlace() {
        val current = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 20), LocalTime.of(9, 0), ZoneOffset.UTC))
        val photoTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 19), LocalTime.of(18, 45), ZoneOffset.UTC))
        val photoLocation = DraftPlace(525_200_000, 134_050_000, PlaceSource.PHOTO.code)
        val extracted = PhotoMetadata(photoTime, photoLocation)

        val autoResult =
            resolvePhotoMetadata(
                currentMoment = current,
                currentPlace = null,
                draftHasExistingContent = false,
                hasPriorPhotos = false,
                autoUsePhotoTimestamp = true,
                extracted = extracted,
            )
        assertEquals(photoTime, autoResult.autoApplyMoment)
        assertNull(autoResult.prompt?.moment)
        assertEquals(photoLocation, autoResult.prompt?.place)

        val existingContent =
            resolvePhotoMetadata(
                currentMoment = current,
                currentPlace = null,
                draftHasExistingContent = true,
                hasPriorPhotos = false,
                autoUsePhotoTimestamp = true,
                extracted = extracted,
            )
        assertNull(existingContent.autoApplyMoment)
        assertEquals(PhotoMetadataSuggestion(photoTime, photoLocation), existingContent.prompt)
    }

    @Test
    fun preservesExistingPlaceAndPriorPhotoTimestampAndIgnoresMissingExif() {
        val current = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 20), LocalTime.of(9, 0), ZoneOffset.UTC))
        val photoTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 18), LocalTime.of(12, 0), ZoneOffset.UTC))
        val existingPlace = DraftPlace(100, 200, PlaceSource.MANUAL.code)
        val photoLocation = DraftPlace(525_200_000, 134_050_000, PlaceSource.PHOTO.code)

        val afterFirstPhoto =
            resolvePhotoMetadata(
                currentMoment = current,
                currentPlace = existingPlace,
                draftHasExistingContent = true,
                hasPriorPhotos = true,
                autoUsePhotoTimestamp = true,
                extracted = PhotoMetadata(photoTime, photoLocation),
            )
        assertNull(afterFirstPhoto.autoApplyMoment)
        assertNull(afterFirstPhoto.prompt)

        val emptyExif =
            resolvePhotoMetadata(
                currentMoment = current,
                currentPlace = null,
                draftHasExistingContent = false,
                hasPriorPhotos = false,
                autoUsePhotoTimestamp = false,
                extracted = PhotoMetadata(null, null),
            )
        assertNull(emptyExif.autoApplyMoment)
        assertNull(emptyExif.prompt)
    }

    @Test
    fun mergesComplementaryMetadataAcrossMixedBatchWithoutOverwritingFirstFields() {
        val firstTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 18), LocalTime.of(10, 0), ZoneOffset.UTC))
        val secondTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 19), LocalTime.of(11, 0), ZoneOffset.UTC))
        val firstPlace = DraftPlace(100, 200, PlaceSource.PHOTO.code)
        val secondPlace = DraftPlace(300, 400, PlaceSource.PHOTO.code)

        val placeThenTime =
            mergePhotoMetadata(
                PhotoMetadata(null, firstPlace),
                PhotoMetadata(secondTime, secondPlace),
            )
        assertEquals(secondTime, placeThenTime.moment)
        assertEquals(firstPlace, placeThenTime.place)

        val timeThenPlace =
            mergePhotoMetadata(
                PhotoMetadata(firstTime, null),
                PhotoMetadata(secondTime, secondPlace),
            )
        assertEquals(firstTime, timeThenPlace.moment)
        assertEquals(secondPlace, timeThenPlace.place)
    }
}
