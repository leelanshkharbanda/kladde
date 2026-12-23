package com.kladde.app.maps

import org.junit.Assert.assertEquals
import org.junit.Test

class MapClusterGridTest {
    @Test fun selectedCellKeepsItsIdentityAndExactMembersWhenAProviderRefreshes() {
        val entry = MapPoint("entry-1", 0, -1, "Fixture entry", "2000-01-02")
        val photo = MapPoint("photo-1", 0, -1, "Fixture photo", "2000-01-01")
        val otherCell = MapPoint("entry-2", 0, 0, "Adjacent fixture", "2000-01-01")
        val added = MapPoint("entry-3", 0, -2, "New fixture entry", "2000-01-03")

        val before = LocalMapClusterer.cluster(listOf(otherCell, entry, photo), cellSizeE7 = 10)
        val selected = before.single { entry in it.points }
        val adjacent = before.single { otherCell in it.points }
        assertEquals(listOf("entry-1", "photo-1"), selected.points.map { it.id })
        assertEquals(listOf("entry-2"), adjacent.points.map { it.id })

        val refreshed = LocalMapClusterer.cluster(listOf(photo, added, otherCell, entry), cellSizeE7 = 10)
        assertEquals(setOf(selected.id, adjacent.id), refreshed.map { it.id }.toSet())
        assertEquals(
            listOf("entry-3", "entry-1", "photo-1"),
            refreshed.single { it.id == selected.id }.points.map { it.id },
        )
        assertEquals(adjacent, refreshed.single { it.id == adjacent.id })
    }
}
