package com.kladde.app.memories

import com.kladde.app.day.DayRequest
import com.kladde.app.gallery.LibraryPhoto
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

internal data class Anniversary(
    val day: MonthDay,
    val today: LocalDate,
    val zone: ZoneId,
) {
    val currentYearStart get() = LocalDate.of(today.year, 1, 1)
    val storedMonthDay get() = day.toString().removePrefix("--")

    fun matches(date: LocalDate): Boolean = date.year < today.year && MonthDay.from(date) == day

    fun priorLibraryDays(): Sequence<LocalDate> {
        val firstSupportedYear = Instant.ofEpochMilli(1).atZone(zone).year
        return ((today.year - 1) downTo firstSupportedYear)
            .asSequence()
            .filter(day::isValidYear)
            .map(day::atYear)
    }
}

typealias AnniversaryPostRow = com.kladde.app.database.AnniversaryPostRow

internal data class AnniversaryPhotoPage(
    val day: DayRequest,
    val photos: List<LibraryPhoto>,
    val hasMore: Boolean,
)

internal data class MemoryYear(
    val date: LocalDate,
    val postCount: Int,
    val posts: List<AnniversaryPostRow>,
    val photos: AnniversaryPhotoPage?,
)

internal fun groupMemories(
    anniversary: Anniversary,
    posts: List<AnniversaryPostRow>,
    libraryDays: Map<LocalDate, AnniversaryPhotoPage>,
): List<MemoryYear> {
    val matchingPosts = posts.groupBy { LocalDate.parse(it.day) }.filterKeys(anniversary::matches)
    val matchingPhotos =
        libraryDays.filter { (date, page) ->
            anniversary.matches(date) && page.day.date == date && page.day.zone == anniversary.zone && page.photos.isNotEmpty()
        }
    return (matchingPosts.keys + matchingPhotos.keys).sortedDescending().map { date ->
        val dayPosts = matchingPosts[date].orEmpty()
        MemoryYear(date, dayPosts.firstOrNull()?.count ?: 0, dayPosts, matchingPhotos[date])
    }
}

internal const val ANNIVERSARY_POSTS_SQL = com.kladde.app.database.ANNIVERSARY_POSTS_SQL
