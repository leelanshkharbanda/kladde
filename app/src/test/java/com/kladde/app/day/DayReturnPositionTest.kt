package com.kladde.app.day

import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DayReturnPositionTest {
    @Test
    fun openDayVisitsSurviveChildBackButNotReplacementPopOrVaultClear() {
        val nav = KladdeNavigationState().apply { setPrivateVisible(true) }
        val positions = DayReturnPositions()
        val original = KladdeRoute.DayDetail("2026-12-10")
        nav.navigate(original)
        val position = positions.position(original)
        position.capture(DayScrollAnchor("post-one", 48), null)
        val child = KladdeRoute.EntryDetail("11111111-1111-4111-8111-111111111111")
        nav.navigate(child)
        positions.retain(nav.activeDayRoutes())
        assertSame(original, nav.activeDayRoutes().single())
        assertSame(position, positions.position(original))

        val nested = KladdeRoute.DayDetail(original.localDay)
        nav.navigate(nested)
        positions.retain(nav.activeDayRoutes())
        assertEquals(2, nav.activeDayRoutes().size)
        assertNotSame(position, positions.position(nested))
        nav.back()
        positions.retain(nav.activeDayRoutes())
        nav.back()
        positions.retain(nav.activeDayRoutes())
        assertSame(position, positions.position(original))
        assertEquals(DayScrollTarget(1, 48), position.restore(listOf("day-hero", "post-one")))

        val next = KladdeRoute.DayDetail("2026-12-11")
        nav.moveDay(original, next)
        positions.retain(nav.activeDayRoutes())
        nav.moveDay(next, original)
        positions.retain(nav.activeDayRoutes())
        assertEquals(DayScrollTarget(0, 0), positions.position(original).restore(listOf("day-hero", "post-one")))

        nav.setPrivateVisible(false)
        assertTrue(nav.activeDayRoutes().isEmpty())
        positions.clear() // The binding is destroyed on a real vault lock.
        nav.setPrivateVisible(true)
        assertNotSame(position, positions.position(original))
        nav.back()
        positions.retain(nav.activeDayRoutes())
        assertTrue(nav.activeDayRoutes().isEmpty())
    }

    @Test
    fun savedKeyWinsOverChangedIndexAndMissingSourceFallsBackOnlyToVisibleSavedPost() {
        val position = DayReturnPosition()
        position.capture(DayScrollAnchor("source-calendar", 31), DayScrollAnchor("post-one", 0))
        assertEquals(DayScrollTarget(2, 31), position.restore(listOf("day-hero", "new", "source-calendar", "post-one")))
        assertEquals(DayScrollTarget(1, 0), position.restore(listOf("day-hero", "post-one")))
        assertEquals(DayScrollTarget(0, 0), position.restore(listOf("day-hero", "post-two")))
    }
}
