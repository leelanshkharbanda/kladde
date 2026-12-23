package com.kladde.app.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DatabaseContractTest {
    @Test
    fun unicodeEmojiMentionAndTagSpansMatchDataContractExample() {
        val body = "☕😀 @ana #tea"
        assertEquals("@ana", body.substring(4, 8))
        assertEquals("#tea", body.substring(9, 13))

        JournalRules.validateNonOverlappingSpans(body, listOf(4 until 8, 9 until 13))

        try {
            JournalRules.validateSpan(body, 2, 5)
            fail("Expected failure when splitting emoji surrogate pair")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            JournalRules.validateNonOverlappingSpans(body, listOf(4 until 8, 7 until 13))
            fail("Expected failure on overlapping spans")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun acceptsLeapDayBothOffsetsInRepeatedHourAndExplicitFixedOffsets() {
        JournalRules.validateMoment("2024-02-29", 1439, "Asia/Kolkata", 19_800)
        JournalRules.validateMoment("2026-11-01", 90, "America/New_York", -14_400)
        JournalRules.validateMoment("2026-11-01", 90, "America/New_York", -18_000)
        JournalRules.validateMoment("2026-10-21", 0, "+05:45", 20_700)
        JournalRules.validateMoment("2026-10-21", 0, "UTC", 0)
        JournalRules.validateMoment("2026-10-21", 0, "-18:00", -64_800)
    }

    @Test
    fun rejectsImpossibleDatesAndNoncanonicalUnicodeDateText() {
        listOf("2025-02-29", "2026-02-31", "2026-04-31", "2026-13-01", "2026-2-01", "２０２６-１０-２１", "+10000-01-01")
            .forEach { day ->
                assertThrows(day, IllegalArgumentException::class.java) {
                    JournalRules.validateMoment(day, 480, "UTC", 0)
                }
            }
    }

    @Test
    fun rejectsUnknownZonesInvalidRangesAndOffsetConflicts() {
        listOf("Mars/Olympus", "bogus", " UTC ", "+18:01", "UＴC", "IST", "").forEach { zone ->
            assertThrows(zone, IllegalArgumentException::class.java) {
                JournalRules.validateMoment("2026-10-21", 480, zone, 0)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            JournalRules.validateMoment("2026-10-21", 480, "+05:45", 19_800)
        }
        assertThrows(IllegalArgumentException::class.java) {
            JournalRules.validateMoment("2026-10-21", 480, "Asia/Kolkata", 64_801)
        }
        listOf(-1, 1440).forEach { minute ->
            assertThrows(IllegalArgumentException::class.java) {
                JournalRules.validateMoment("2026-10-21", minute, "UTC", 0)
            }
        }
    }

    @Test
    fun moodRoundingAndPeriodsFollowDataContractFixture() {
        assertEquals(MoodPeriod.MORNING, JournalRules.moodPeriod(0))
        assertEquals(MoodPeriod.MORNING, JournalRules.moodPeriod(719))
        assertEquals(MoodPeriod.MIDDAY, JournalRules.moodPeriod(720))
        assertEquals(MoodPeriod.MIDDAY, JournalRules.moodPeriod(1079))
        assertEquals(MoodPeriod.EVENING, JournalRules.moodPeriod(1080))
        assertEquals(MoodPeriod.EVENING, JournalRules.moodPeriod(1439))

        // Fixture: moods 1 and 2 before noon, 5 at noon, no evening -> Morning 2, Midday 5, Evening null, Daily 3.
        assertEquals(2, JournalRules.roundHalfUpMean(listOf(1, 2)))
        assertEquals(5, JournalRules.roundHalfUpMean(listOf(5)))
        assertNull(JournalRules.roundHalfUpMean(emptyList()))
        assertEquals(3, JournalRules.roundHalfUpMean(listOf(1, 2, 5)))
        // QA fixture: moods 2 and 3 before noon, 5 at noon -> Morning 3, Midday 5, Daily 3.
        assertEquals(3, JournalRules.roundHalfUpMean(listOf(2, 3)))
        assertEquals(3, JournalRules.roundHalfUpMean(listOf(2, 3, 5)))
    }

    @Test
    fun moodRoundingAvoidsIntOverflowOnLargeInputs() {
        assertEquals(Int.MAX_VALUE, JournalRules.roundHalfUpMean(listOf(Int.MAX_VALUE, Int.MAX_VALUE)))
        assertEquals(Int.MAX_VALUE, JournalRules.roundHalfUpMean(listOf(Int.MAX_VALUE - 1, Int.MAX_VALUE)))
        assertEquals(1_073_741_824, JournalRules.roundHalfUpMean(listOf(1, Int.MAX_VALUE)))
        assertEquals(4, JournalRules.roundHalfUpMean(List(1_000_000) { if (it % 2 == 0) 3 else 4 }))
    }

    @Test
    fun publishAndSafeFtsQueryRulesRejectInvalidInputs() {
        assertFalse(JournalRules.canPublishEntry("   ", mood = null, readyMediaCount = 0))
        assertTrue(JournalRules.canPublishEntry("hello", mood = null, readyMediaCount = 0))
        assertTrue(JournalRules.canPublishEntry("", mood = 4, readyMediaCount = 0))
        assertTrue(JournalRules.canPublishEntry("", mood = null, readyMediaCount = 1))

        assertNull(JournalRules.buildSafeFtsQuery("... --- !!! \"\""))
        assertEquals("\"station\"* \"ana\"*", JournalRules.buildSafeFtsQuery("station @ana"))
        assertEquals("\"tea\"* \"OR\"* \"walk\"*", JournalRules.buildSafeFtsQuery("tea OR walk"))
    }
}
