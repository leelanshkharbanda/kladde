package com.kladde.app.profile

import java.time.LocalDate
import java.time.YearMonth

internal data class ProfileOverview(
    val ownerName: String?,
    val totals: ProfileTotals,
    val currentStreak: Int,
)

internal data class ProfileDayCount(
    val day: LocalDate,
    val postCount: Int,
)

internal data class ProfileMonth(
    val month: YearMonth,
    val active: List<ProfileDayCount>,
    val people: List<ProfilePersonCount>,
    val tags: List<ProfileTagCount>,
    val moods: List<ProfileMoodCount>,
) {
    val postCount: Int get() = active.sumOf(ProfileDayCount::postCount)
    val activeDays: Int get() = active.size
    val ratedPosts: Int get() = moods.sumOf(ProfileMoodCount::postCount)

    fun graph(): List<ProfileDayCount> {
        val counts = active.associate { it.day to it.postCount }
        return (1..month.lengthOfMonth()).map {
            val day = month.atDay(it)
            ProfileDayCount(day, counts[day] ?: 0)
        }
    }
}
