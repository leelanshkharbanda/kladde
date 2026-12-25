package com.kladde.app.feed

import com.kladde.app.database.EntryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class FeedContractTest {
    private val today = LocalDate.of(2026, 12, 20)

    @Test
    fun relativeFeedDateHandlesTodayYesterdayAndOlderDaysAcrossMidnight() {
        val formatter: (String) -> String = { "FMT:$it" }
        assertEquals("Today", relativeFeedDate("2026-12-20", today, "Today", "Yesterday", formatter))
        assertEquals("Yesterday", relativeFeedDate("2026-12-19", today, "Today", "Yesterday", formatter))
        assertEquals("FMT:2026-12-18", relativeFeedDate("2026-12-18", today, "Today", "Yesterday", formatter))
        assertEquals("Today", relativeFeedDate("2026-12-21", today.plusDays(1), "Today", "Yesterday", formatter))
        assertEquals("Yesterday", relativeFeedDate("2026-12-20", today.plusDays(1), "Today", "Yesterday", formatter))
    }

    @Test
    fun itemsGroupsEntriesBySavedDayPreservingOrderAndNewerEdge() {
        val rows =
            listOf(
                entry("c", "2026-12-20", occurredMs = 1_000L),
                entry("b", "2026-12-20", occurredMs = 1_000L),
                entry("a", "2026-12-19", occurredMs = 999L),
            )
        val summaries =
            mapOf(
                "2026-12-20" to FeedDaySummary("2026-12-20", entries = 2, photos = 1),
                "2026-12-19" to FeedDaySummary("2026-12-19", entries = 1, photos = 0),
            )
        val window = FeedWindow(rows, summaries, hasNewer = true, hasOlder = true)
        val items = window.items()

        assertEquals(
            listOf("newer", "day-2026-12-20", "c", "b", "day-2026-12-19", "a"),
            items.map(FeedItem::key),
        )
        assertEquals(FeedCursor("2026-12-20", 1_000L, "c"), window.edge(FeedDirection.Newer))
        assertEquals(FeedCursor("2026-12-19", 999L, "a"), window.edge(FeedDirection.Older))

        assertEquals(
            FeedAnchor(FeedCursor("2026-12-20", 1_000L, "c"), offset = 0, atHeader = true),
            items.visibleAnchor(index = 0, offset = 42),
        )
        assertEquals(
            FeedAnchor(FeedCursor("2026-12-20", 1_000L, "b"), offset = 19, atHeader = false),
            items.visibleAnchor(index = 3, offset = 19),
        )
        assertEquals(1, items.indexOfAnchor(FeedAnchor(FeedCursor("2026-12-20", 1_000L, "c"), 0, atHeader = true)))
        assertEquals(5, items.indexOfAnchor(FeedAnchor(FeedCursor("2026-12-19", 999L, "a"), 8, atHeader = false)))
        assertEquals(0, items.indexOfAnchor(FeedAnchor(FeedCursor("2026-12-18", 1L, "missing"), 0, atHeader = false)))
        assertEquals(0, items.indexOfAnchor(null))
    }

    @Test
    fun edgeReturnsNullWhenNoMorePagesOrEmptyWindow() {
        val empty = FeedWindow(emptyList(), emptyMap(), hasNewer = true, hasOlder = true)
        assertNull(empty.edge(FeedDirection.Newer))
        assertNull(empty.edge(FeedDirection.Older))

        val single =
            FeedWindow(
                rows = listOf(entry("only", "2026-12-20", occurredMs = 500L)),
                days = mapOf("2026-12-20" to FeedDaySummary("2026-12-20", 1, 0)),
                hasNewer = false,
                hasOlder = false,
            )
        assertNull(single.edge(FeedDirection.Newer))
        assertNull(single.edge(FeedDirection.Older))
    }

    @Test
    fun feedPositionScopesAnchorsToTheCurrentVaultGeneration() {
        val position = FeedPosition()
        val anchor = FeedAnchor(FeedCursor("2026-12-20", 500L, "e1"), offset = 12, atHeader = true)
        position.save("gen-1", anchor)
        assertEquals(anchor, position.read("gen-1"))
        assertNull(position.read("gen-2"))

        position.save("gen-2", null)
        assertNull(position.read("gen-1"))
        assertNull(position.read("gen-2"))
    }

    private fun entry(
        id: String,
        day: String,
        occurredMs: Long,
    ) = EntryEntity(
        id = id,
        body = "Synthetic $id",
        occurredMs = occurredMs,
        zoneId = "Asia/Kolkata",
        offsetSec = 19_800,
        localDay = day,
        minute = 0,
        createdMs = occurredMs,
        updatedMs = occurredMs,
    )
}
