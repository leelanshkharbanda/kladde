package com.kladde.app.profile

import com.kladde.app.database.KladdeDatabase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.YearMonth

internal class ProfileRepository(
    private val db: KladdeDatabase,
) {
    private val stats = db.profileDao()

    fun observeOverview(today: LocalDate) =
        stats
            .observeOverview(today.toString())
            .map {
                ProfileOverview(it.ownerName, ProfileTotals(it.postCount, it.activeDays, it.bookmarkCount), it.currentStreak)
            }.distinctUntilChanged()

    fun observeMonth(month: YearMonth) =
        stats
            .observeMonth(month.atDay(1).toString(), month.atEndOfMonth().toString())
            .map { rows ->
                val days = mutableListOf<ProfileDayCount>()
                val people = mutableListOf<ProfilePersonCount>()
                val tags = mutableListOf<ProfileTagCount>()
                val moods = mutableListOf<ProfileMoodCount>()
                for (row in rows) {
                    when (row.kind) {
                        0 -> days += ProfileDayCount(LocalDate.parse(row.rowKey), row.postCount)
                        1 -> people += ProfilePersonCount(row.rowKey, requireNotNull(row.name), row.extra, row.postCount)
                        2 -> tags += ProfileTagCount(row.rowKey, requireNotNull(row.name), row.extra, row.postCount)
                        3 -> moods += ProfileMoodCount(requireNotNull(row.rating), row.postCount)
                        else -> error("Unknown profile row kind")
                    }
                }
                ProfileMonth(month, days, people, tags, moods)
            }.distinctUntilChanged()

    fun observeBookmarks() = db.entryDao().observeBookmarks().distinctUntilChanged()
}
