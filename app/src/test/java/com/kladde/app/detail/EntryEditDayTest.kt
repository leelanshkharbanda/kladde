package com.kladde.app.detail

import com.kladde.app.entries.EntryMoment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class EntryEditDayTest {
    private val saved =
        checkNotNull(
            EntryMoment.fromLocal(LocalDate.of(2026, 10, 24), LocalTime.of(2, 30), ZoneId.of("Europe/Berlin")),
        )

    @Test
    fun selectingAnotherDayKeepsWallTimeAndRecordedZone() {
        val result = checkNotNull(saved.editOnDay(LocalDate.of(2026, 10, 26)))
        assertEquals("2026-10-26", result.localDay)
        assertEquals(saved.minute, result.minute)
        assertEquals(saved.zoneId, result.zoneId)
        assertEquals(3600, result.offsetSec)
        assertEquals(saved, saved.editOnDay(LocalDate.parse(saved.localDay)))
    }

    @Test
    fun skippedTimeIsRejectedAndRepeatedTimeRequiresExplicitOffset() {
        assertNull(saved.editOnDay(LocalDate.of(2026, 3, 29)))
        val repeated = LocalDate.of(2026, 10, 25)
        assertNull(saved.editOnDay(repeated))
        val early = checkNotNull(saved.editOnDay(repeated, ZoneOffset.ofHours(2)))
        val late = checkNotNull(saved.editOnDay(repeated, ZoneOffset.ofHours(1)))
        assertEquals(saved.minute, early.minute)
        assertEquals(saved.minute, late.minute)
        assertNotEquals(early.occurredMs, late.occurredMs)
        assertNull(saved.editOnDay(repeated, ZoneOffset.UTC))
    }
}
