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

data class AnniversaryPostRow(
    val day: String,
    val id: String,
    val preview: String,
    val count: Int,
)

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

internal const val ANNIVERSARY_POSTS_SQL = """
WITH RECURSIVE years(y, max_y) AS (
    SELECT CAST(substr(min_day, 1, 4) AS INTEGER),
           CAST(substr(:currentYearStart, 1, 4) AS INTEGER) - 1
      FROM (
          SELECT local_day AS min_day
            FROM entry
           WHERE local_day >= '0001-01-01' AND local_day < :currentYearStart
           ORDER BY local_day ASC
           LIMIT 1
      )
     WHERE CAST(substr(min_day, 1, 4) AS INTEGER) <= CAST(substr(:currentYearStart, 1, 4) AS INTEGER) - 1
    UNION ALL
    SELECT y + 1, max_y FROM years WHERE y < max_y
),
matched AS (
    SELECT e.id, e.local_day,
           COUNT(*) OVER (PARTITION BY e.local_day) AS post_count,
           ROW_NUMBER() OVER (PARTITION BY e.local_day ORDER BY e.occurred_ms ASC, e.id ASC) AS preview_order
      FROM years CROSS JOIN entry AS e
     WHERE e.local_day = printf('%04d-%s', years.y, :monthDay)
)
SELECT matched.local_day AS day, entry.id AS id, substr(entry.body, 1, 240) AS preview,
       matched.post_count AS count
  FROM matched CROSS JOIN entry ON entry.id = matched.id
 WHERE matched.preview_order <= 3
 ORDER BY matched.local_day DESC, matched.preview_order ASC
"""
