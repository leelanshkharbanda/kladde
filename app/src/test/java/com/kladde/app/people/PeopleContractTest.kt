package com.kladde.app.people

import com.kladde.app.database.PersonEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class PeopleContractTest {
    private val annaOne =
        PersonDirectoryRow(
            PersonEntity("p1", "anna", "anna", "Anna", createdMs = 0, updatedMs = 0),
            entryCount = 2,
        )
    private val annaTwo =
        PersonDirectoryRow(
            PersonEntity("p2", "anna-north", "anna-north", "Anna", createdMs = 0, updatedMs = 0),
            entryCount = 1,
        )
    private val nora =
        PersonDirectoryRow(
            PersonEntity("p3", "nora", "nora", "Nora", createdMs = 0, updatedMs = 0),
            entryCount = 0,
        )

    @Test
    fun directorySearchSeparatesHandleOnlyAndDisplayNameQueriesAndTreatsWildcardsLiterally() {
        val rows = listOf(annaOne, annaTwo, nora)
        assertEquals(rows, filterPeopleDirectory(rows, "   ", ::key))
        assertEquals(listOf("p1", "p2"), filterPeopleDirectory(rows, "ＡＮＮＡ", ::key).map { it.person.id })
        assertEquals(listOf("p2"), filterPeopleDirectory(rows, "@north", ::key).map { it.person.id })
        assertEquals(emptyList<String>(), filterPeopleDirectory(rows, "@Anna-west", ::key).map { it.person.id })
        assertEquals(emptyList<String>(), filterPeopleDirectory(rows, "%", ::key).map { it.person.id })
        assertEquals(emptyList<String>(), filterPeopleDirectory(rows, "_", ::key).map { it.person.id })
    }

    @Test
    fun activityGridStacksSevenLocaleWeekdaysExcludesFutureDaysAndLabelsMonthsOnce() {
        val today = LocalDate.of(2026, 10, 21)
        val activity =
            listOf(
                PersonActivity("2026-10-21", 2),
                PersonActivity("2026-09-30", 1),
                PersonActivity("2026-10-25", 9),
                PersonActivity("2026-08-01", 0),
            )
        val usGrid = buildPersonActivityGrid(activity, today, weekCount = 4, locale = Locale.US)
        assertEquals(4, usGrid.weeks.size)
        assertEquals(
            7,
            usGrid.weeks
                .first()
                .days.size,
        )
        assertEquals(LocalDate.of(2026, 9, 27), usGrid.weeks.first().start)
        assertEquals(
            2,
            usGrid.weeks
                .last()
                .days
                .first { it.date == today }
                .entryCount,
        )
        assertEquals(
            LocalDate.of(2026, 10, 24),
            usGrid.weeks
                .last()
                .days
                .last()
                .date,
        )
        assertEquals(
            0,
            usGrid.weeks
                .last()
                .days
                .last()
                .entryCount,
        )
        assertEquals(
            false,
            usGrid.weeks
                .last()
                .days
                .last()
                .inRange,
        )
        assertEquals(listOf("Sep", "Oct"), usGrid.monthLabels.map { it.label })
        assertEquals(
            listOf(PersonActivity("2026-10-25", 9), PersonActivity("2026-10-21", 2), PersonActivity("2026-09-30", 1)),
            usGrid.activeDays,
        )

        val deGrid = buildPersonActivityGrid(activity, today, weekCount = 4, locale = Locale.GERMANY)
        assertEquals(LocalDate.of(2026, 9, 28), deGrid.weeks.first().start)
        assertEquals(
            0,
            deGrid.weeks
                .last()
                .days
                .first { it.date == LocalDate.of(2026, 10, 25) }
                .entryCount,
        )
        assertEquals(
            false,
            deGrid.weeks
                .last()
                .days
                .first { it.date == LocalDate.of(2026, 10, 25) }
                .inRange,
        )
    }

    @Test
    fun avatarCropAndRotationClampInsideRotatedBoundsAndHandleNonFiniteInput() {
        assertEquals(1200 to 800, rotatedDimensions(1200, 800, 0))
        assertEquals(800 to 1200, rotatedDimensions(1200, 800, 1))
        assertEquals(800 to 1200, rotatedDimensions(1200, 800, -1))
        assertEquals(1200 to 800, rotatedDimensions(1200, 800, 6))

        assertEquals(CropRect(200, 0, 800), computeAvatarCropRect(1200, 800, AvatarCropTransform()))
        assertEquals(
            CropRect(0, 0, 400),
            computeAvatarCropRect(1200, 800, AvatarCropTransform(zoom = 2f, panX = -5f, panY = -5f)),
        )
        assertEquals(
            CropRect(800, 400, 400),
            computeAvatarCropRect(1200, 800, AvatarCropTransform(zoom = 2f, panX = 5f, panY = 5f)),
        )
        assertEquals(
            CropRect(200, 0, 800),
            computeAvatarCropRect(1200, 800, AvatarCropTransform(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -5)),
        )
        assertEquals(1, AvatarCropTransform(rotationQuarterTurns = 0).rotatedClockwise().rotationQuarterTurns)
        assertEquals(0, AvatarCropTransform(rotationQuarterTurns = 3).rotatedClockwise().rotationQuarterTurns)
    }

    @Test
    fun strippingDeletedPersonFromDraftKeepsPlainTextAndOtherMentions() {
        val moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T10:00:00Z"), ZoneId.of("UTC"))
        val kept = DraftMention(DraftIdentity.Existing("p2"), TextSpan(9, 20))
        val pending = DraftMention(DraftIdentity.Pending("sam"), TextSpan(25, 29))
        val payload =
            DraftPayload(
                moment = moment,
                body = "Saw @ana @anna-north and @sam",
                mentions =
                    listOf(
                        DraftMention(DraftIdentity.Existing("p1"), TextSpan(4, 8)),
                        kept,
                        pending,
                    ),
            )
        assertNull(stripDeletedPersonFromDraft(payload, "missing"))
        val stripped = checkNotNull(stripDeletedPersonFromDraft(payload, "p1"))
        assertEquals("Saw @ana @anna-north and @sam", stripped.body)
        assertEquals(listOf(kept, pending), stripped.mentions)
    }

    private fun key(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
}
