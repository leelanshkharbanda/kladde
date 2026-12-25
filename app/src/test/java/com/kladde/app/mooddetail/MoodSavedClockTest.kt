package com.kladde.app.mooddetail

import com.kladde.app.database.MoodPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MoodSavedClockTest {
    @Test
    fun repeatedFallBackMinuteCountsBothSavedRatingsEvenWhenDisplayZoneCrossesNoon() {
        val day = LocalDate.parse("2026-11-01")
        val savedZone = ZoneId.of("America/New_York")
        val displayZone = ZoneId.of("Asia/Kolkata")
        val daylight = Instant.parse("2026-11-01T05:30:00Z")
        val standard = Instant.parse("2026-11-01T06:30:00Z")
        val unrated = Instant.parse("2026-11-01T07:00:00Z")
        val posts =
            listOf(
                post("daylight", daylight, savedZone, 2),
                post("standard", standard, savedZone, 3),
                post("unrated", unrated, savedZone, null),
            )

        assertEquals(listOf(11, 12), listOf(daylight, standard).map { it.atZone(displayZone).hour })
        val mood = DailyMood.fromPosts(day, posts)
        assertEquals(day, mood.day)
        assertEquals(3, mood.postCount)
        assertEquals(listOf("daylight", "standard"), mood.samples.map { it.entryId })
        assertEquals(listOf(90, 90), mood.samples.map { it.minute })
        assertEquals(listOf(-14_400, -18_000), mood.samples.map { it.offsetSec })
        assertEquals(MoodAverage(sum = 5, count = 2), mood.periods.getValue(MoodPeriod.MORNING))
        assertEquals(3, mood.daily.score)
        assertNull(mood.periods.getValue(MoodPeriod.MIDDAY).score)
        assertNull(mood.periods.getValue(MoodPeriod.EVENING).score)
    }

    private fun post(
        id: String,
        instant: Instant,
        savedZone: ZoneId,
        rating: Int?,
    ): MoodPost {
        val saved = instant.atZone(savedZone)
        return MoodPost(
            day = saved.toLocalDate().toString(),
            entryId = id,
            occurredMs = instant.toEpochMilli(),
            offsetSec = saved.offset.totalSeconds,
            minute = saved.hour * 60 + saved.minute,
            rating = rating,
        )
    }
}
