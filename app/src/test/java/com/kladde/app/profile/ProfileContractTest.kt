package com.kladde.app.profile

import com.kladde.app.entries.EntryMoment
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class ProfileContractTest {
    @Test
    fun chartsPreserveSavedWallDateAndZeroDaysWithoutInventingAMood() {
        val instant = Instant.parse("2024-03-01T07:30:00Z")
        val west = EntryMoment.fromInstant(instant, ZoneId.of("America/Los_Angeles"))
        val east = EntryMoment.fromInstant(instant, ZoneId.of("Europe/Berlin"))
        assertEquals("2024-02-29", west.localDay)
        assertEquals("2024-03-01", east.localDay)
        val newYork = ZoneId.of("America/New_York")
        val beforeJump = EntryMoment.fromInstant(Instant.parse("2024-03-10T06:30:00Z"), newYork)
        val afterJump = EntryMoment.fromInstant(Instant.parse("2024-03-10T07:30:00Z"), newYork)
        assertEquals(listOf("2024-03-10" to 90, "2024-03-10" to 210), listOf(beforeJump, afterJump).map { it.localDay to it.minute })
        val end = LocalDate.parse(west.localDay)
        val month = ProfileMonth(YearMonth.of(2024, 2), listOf(ProfileDayCount(end, 2)), emptyList(), emptyList(), emptyList())
        assertEquals(2, month.postCount)
        assertEquals(1, month.activeDays)
        assertEquals(0, month.ratedPosts)
        assertEquals(29, month.graph().size)
        assertEquals(ProfileDayCount(LocalDate.of(2024, 2, 28), 0), month.graph()[27])
        assertEquals(ProfileDayCount(end, 2), month.graph()[28])
    }
}
