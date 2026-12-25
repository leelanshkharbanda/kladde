package com.kladde.app.memories

import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.gallery.GalleryOrderKey
import com.kladde.app.gallery.LibraryPhoto
import com.kladde.app.gallery.LibraryPhotoId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

class MemoriesContractTest {
    private val zone = ZoneId.of("America/New_York")
    private val owner = DayOwnerToken()

    @Test
    fun previousFebruary29sRequireActualLeapYears() {
        val target = Anniversary(MonthDay.of(2, 29), LocalDate.parse("2028-02-29"), zone)
        val dates =
            target
                .priorLibraryDays()
                .take(3)
                .map(LocalDate::toString)
                .toList()
        assertEquals(listOf("2024-02-29", "2020-02-29", "2016-02-29"), dates)
        assertFalse(target.matches(LocalDate.parse("2023-02-28")))
        assertFalse(target.matches(LocalDate.parse("2028-02-29")))
        assertFalse(target.matches(LocalDate.parse("2032-02-29")))
    }

    @Test
    fun aPhotoOnlyYearDoesNotHideARealPostThatOwnsAnIndependentCopy() {
        val target = Anniversary(MonthDay.of(2, 29), LocalDate.parse("2028-03-01"), zone)
        val leap = LocalDate.parse("2024-02-29")
        val onlyPhoto = LocalDate.parse("2020-02-29")
        val current = LocalDate.parse("2028-02-29")
        val journal =
            listOf(
                AnniversaryPostRow(leap.toString(), "published-with-owned-copy", "Walk by the old mill", 1),
                AnniversaryPostRow(current.toString(), "current-post", "Current year", 1),
                AnniversaryPostRow("2023-02-28", "not-a-substitute", "Another date", 1),
            )
        val photo = externalPhoto(leap, 10)
        val photos = mapOf(leap to photo, onlyPhoto to externalPhoto(onlyPhoto, 20), current to externalPhoto(current, 25))

        val full = groupMemories(target, journal, photos)
        assertEquals(listOf(leap, onlyPhoto), full.map { it.date })
        assertEquals(listOf(1, 0), full.map { it.postCount })
        assertEquals("published-with-owned-copy", full[0].posts.single().id)
        assertEquals(
            LibraryPhotoId("fixture_volume", 10),
            full[0]
                .photos
                ?.photos
                ?.single()
                ?.id,
        )
        assertTrue(full[1].posts.isEmpty())

        val revoked = groupMemories(target, journal, emptyMap()).single()
        assertEquals(leap, revoked.date)
        assertEquals("published-with-owned-copy", revoked.posts.single().id)
        assertEquals(null, revoked.photos)
    }

    @Test
    fun midnightAndForeignPhotoTicketsCannotRetainWrongAnniversaries() {
        val june14 = LocalDate.parse("2026-06-14")
        val first = Anniversary(MonthDay.from(june14), june14, zone)
        val june15 = june14.plusDays(1)
        val midnight = Anniversary(MonthDay.from(june15), june15, zone)
        val prior = LocalDate.parse("2025-06-14")
        val other = LocalDate.parse("2025-06-15")
        val posts = listOf(AnniversaryPostRow(prior.toString(), "one", "Old date", 1))
        assertEquals(listOf(prior), groupMemories(first, posts, emptyMap()).map { it.date })
        val mislabelledTicket = mapOf(other to externalPhoto(prior, 5))
        val wrongZone = externalPhoto(other, 5).let { it.copy(day = it.day.copy(zone = ZoneId.of("UTC"))) }
        assertTrue(groupMemories(midnight, posts, mislabelledTicket).isEmpty())
        assertTrue(groupMemories(midnight, posts, mapOf(other to wrongZone)).isEmpty())
        assertEquals(listOf(other), groupMemories(midnight, posts, mapOf(other to externalPhoto(other, 5))).map { it.date })
    }

    @Test
    fun deletingPostsUpdatesGroupsAndPreservesPhotoOnlyYears() {
        val target = Anniversary(MonthDay.of(10, 21), LocalDate.parse("2026-10-21"), zone)
        val year2025 = LocalDate.parse("2025-10-21")
        val year2024 = LocalDate.parse("2024-10-21")
        val year2023 = LocalDate.parse("2023-10-21")
        val posts =
            listOf(
                AnniversaryPostRow(year2025.toString(), "p-2025", "Sentinel text memory", 1),
                AnniversaryPostRow(year2024.toString(), "p-2024", "Post sharing photo", 1),
            )
        val photos =
            mapOf(
                year2024 to externalPhoto(year2024, 101),
                year2023 to externalPhoto(year2023, 102),
            )
        val before = groupMemories(target, posts, photos)
        assertEquals(listOf(year2025, year2024, year2023), before.map { it.date })

        // Delete the post in 2024: the year remains visible as a photo-only memory.
        val afterDelete2024 = groupMemories(target, posts.filterNot { it.id == "p-2024" }, photos)
        assertEquals(listOf(year2025, year2024, year2023), afterDelete2024.map { it.date })
        assertEquals(0, afterDelete2024[1].postCount)
        assertTrue(afterDelete2024[1].posts.isEmpty())
        assertEquals(
            LibraryPhotoId("fixture_volume", 101),
            afterDelete2024[1]
                .photos
                ?.photos
                ?.single()
                ?.id,
        )

        // Delete the post in 2025 (no library photos): that year is dropped completely.
        val afterDelete2025 = groupMemories(target, emptyList(), photos)
        assertEquals(listOf(year2024, year2023), afterDelete2025.map { it.date })
    }

    @Test
    fun anniversaryPhotosStateEvictsOnStartAndClearAndIgnoresEmptyPages() {
        val state = AnniversaryPhotos(revision = 7L, loading = true)
        val day = LocalDate.parse("2024-02-29")
        val emptyPage = AnniversaryPhotoPage(DayRequest(day, zone, owner, 1L), emptyList(), hasMore = false)
        state.publish(emptyPage)
        assertTrue(state.days.isEmpty())

        val realPage = externalPhoto(day, 42L)
        state.publish(realPage)
        assertEquals(listOf(day), state.days.keys.toList())
        state.finish()
        assertFalse(state.isLoading)

        // Re-scan clears previously published photos so deletions disappear.
        state.start()
        assertTrue(state.days.isEmpty())
        assertTrue(state.isLoading)

        // Revocation invalidation evicts everything and stops loading.
        state.publish(realPage)
        state.clear()
        assertTrue(state.days.isEmpty())
        assertFalse(state.isLoading)
    }

    @Test
    fun yearNavigationOrdersDescendingExcludesCurrentYearAndPreservesTotalPostCount() {
        val today = LocalDate.parse("2026-10-21")
        val target = Anniversary(MonthDay.of(10, 21), today, zone)
        val posts =
            listOf(
                AnniversaryPostRow("2026-10-21", "today-post", "Must not appear", 1),
                AnniversaryPostRow("2027-10-21", "future-post", "Must not appear", 1),
                AnniversaryPostRow("2025-10-21", "p1", "First", 5),
                AnniversaryPostRow("2025-10-21", "p2", "Second", 5),
                AnniversaryPostRow("2025-10-21", "p3", "Third", 5),
                AnniversaryPostRow("2022-10-21", "old", "Older year", 1),
            )
        val grouped = groupMemories(target, posts, emptyMap())
        assertEquals(listOf(LocalDate.parse("2025-10-21"), LocalDate.parse("2022-10-21")), grouped.map { it.date })
        assertEquals(5, grouped[0].postCount)
        assertEquals(3, grouped[0].posts.size)
        assertEquals(1, grouped[1].postCount)
    }

    private fun externalPhoto(
        day: LocalDate,
        item: Long,
    ): AnniversaryPhotoPage {
        val request = DayRequest(day, zone, owner, item)
        return AnniversaryPhotoPage(
            request,
            listOf(
                LibraryPhoto(
                    GalleryOrderKey(
                        request.window.start.toEpochMilli() + 1000,
                        LibraryPhotoId("fixture_volume", item),
                    ),
                    1,
                ),
            ),
            false,
        )
    }
}
