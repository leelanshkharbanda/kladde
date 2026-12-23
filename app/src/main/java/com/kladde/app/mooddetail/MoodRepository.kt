package com.kladde.app.mooddetail

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate

internal class MoodRepository(
    private val moods: MoodDao,
) {
    fun observeDay(day: LocalDate): Flow<DailyMood> = observeRange(day, day).map { it[day] ?: DailyMood.fromPosts(day, emptyList()) }

    fun observeRange(
        startDay: LocalDate,
        endDay: LocalDate,
    ): Flow<Map<LocalDate, DailyMood>> {
        require(startDay <= endDay) { "Mood date range is reversed" }
        return moods
            .observeMoodPosts(startDay.toString(), endDay.toString())
            .map { posts ->
                posts.groupBy(MoodPost::day).entries.associate { (savedDay, dayPosts) ->
                    val day = LocalDate.parse(savedDay)
                    day to DailyMood.fromPosts(day, dayPosts)
                }
            }.distinctUntilChanged()
    }
}
