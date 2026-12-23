package com.kladde.app.mooddetail

import com.kladde.app.database.MoodPeriod
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MooddetailContractTest {
    private val day = LocalDate.parse("2030-01-02")

    @Test
    fun dailyMeanWeightsEachRatingOnceAndRetainsTheExplanation() {
        val mood =
            DailyMood.fromPosts(
                day,
                listOf(
                    post("one", 0, 2),
                    post("two", 719, 3),
                    post("three", 720, 5),
                    post("no-rating", 1080, null),
                ),
            )

        assertEquals(4, mood.postCount)
        assertEquals(listOf("one", "two", "three"), mood.samples.map { it.entryId })
        assertEquals(MoodAverage(sum = 5, count = 2), mood.periods[MoodPeriod.MORNING])
        assertEquals(MoodAverage(sum = 5, count = 1), mood.periods[MoodPeriod.MIDDAY])
        assertEquals(MoodAverage(sum = 0, count = 0), mood.periods[MoodPeriod.EVENING])
        assertEquals(listOf(3, 5, null), MoodPeriod.entries.map { mood.periods.getValue(it).score })
        assertEquals(MoodAverage(sum = 10, count = 3), mood.daily)
        assertEquals(3, mood.daily.score)
    }

    @Test
    fun recordedMinutesChangePeriodExactlyAtNoonAndSix() {
        val mood =
            DailyMood.fromPosts(
                day,
                listOf(
                    post("midnight", 0, 4),
                    post("before-noon", 719, 2),
                    post("noon", 720, 1),
                    post("before-six", 1079, 4),
                    post("six", 1080, 3),
                    post("before-midnight", 1439, 5),
                ),
            )

        assertEquals(
            listOf(
                MoodPeriod.MORNING,
                MoodPeriod.MORNING,
                MoodPeriod.MIDDAY,
                MoodPeriod.MIDDAY,
                MoodPeriod.EVENING,
                MoodPeriod.EVENING,
            ),
            mood.samples.map { it.period },
        )
        assertEquals(listOf(3, 3, 4), MoodPeriod.entries.map { mood.periods.getValue(it).score })
    }

    @Test
    fun noRatingIsDifferentFromNeutralAndDeletionRecomputesFromCurrentPosts() {
        val unrated = post("unrated", 720, null)
        val recorded = post("neutral", 1080, 3)

        val withRating = DailyMood.fromPosts(day, listOf(unrated, recorded))
        val afterDelete = DailyMood.fromPosts(day, listOf(unrated))
        val empty = DailyMood.fromPosts(day, emptyList())

        assertEquals(2, withRating.postCount)
        assertEquals(3, withRating.daily.score)
        assertEquals(3, withRating.periods.getValue(MoodPeriod.EVENING).score)
        assertEquals(1, afterDelete.postCount)
        assertNull(afterDelete.daily.score)
        assertEquals(listOf(null, null, null), MoodPeriod.entries.map { afterDelete.periods.getValue(it).score })
        assertEquals(0, empty.postCount)
        assertNull(empty.daily.score)
    }

    @Test
    fun savedOffsetAndMinuteWinOverTheInstantAndCurrentZone() {
        val instant = Instant.parse("2030-01-02T18:29:00Z").toEpochMilli()
        val kolkata = MoodPost(day.toString(), "travel", instant, 19800, 1439, 4)
        val nextDay = day.plusDays(1)
        val tokyo = MoodPost(nextDay.toString(), "travel", instant, 32400, 209, 4)

        val beforeEdit = DailyMood.fromPosts(day, listOf(kolkata))
        val afterEdit = DailyMood.fromPosts(nextDay, listOf(tokyo))

        assertEquals(day, beforeEdit.day)
        assertEquals(MoodPeriod.EVENING, beforeEdit.samples.single().period)
        assertEquals(nextDay, afterEdit.day)
        assertEquals(MoodPeriod.MORNING, afterEdit.samples.single().period)
        assertEquals(instant, afterEdit.samples.single().occurredMs)
        assertEquals(32400, afterEdit.samples.single().offsetSec)
    }

    @Test
    fun dayObservationsFollowNewSnapshotsAndRangeKeepsOnlyPopulatedDays() =
        runBlocking {
            val nextDay = day.plusDays(1)
            val original = post("edited", 719, 2)
            val moved = post("edited", 720, 4).copy(day = nextDay.toString())
            val unchanged = post("unchanged", 1080, 5).copy(day = nextDay.toString())
            val snapshots = MutableStateFlow(listOf(original, unchanged))
            val repository =
                MoodRepository(
                    object : MoodDao {
                        override fun observeMoodPosts(
                            startDay: String,
                            endDay: String,
                        ) = snapshots.map { rows -> rows.filter { it.day in startDay..endDay } }
                    },
                )

            withTimeout(5_000) {
                val oldDay =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        repository
                            .observeDay(day)
                            .map { it.daily.score }
                            .take(2)
                            .toList()
                    }
                snapshots.value = listOf(moved, unchanged)

                assertEquals(listOf(2, null), oldDay.await())
                val range = repository.observeRange(day, nextDay).first()
                assertEquals(setOf(nextDay), range.keys)
                assertEquals(2, range.getValue(nextDay).postCount)
                assertEquals(5, range.getValue(nextDay).daily.score)
                assertEquals(
                    4,
                    range
                        .getValue(nextDay)
                        .periods
                        .getValue(MoodPeriod.MIDDAY)
                        .score,
                )
            }
        }

    private fun post(
        id: String,
        minute: Int,
        rating: Int?,
    ) = MoodPost(day.toString(), id, day.toEpochDay() * 86_400_000L + minute * 60_000L, 0, minute, rating)
}
