package com.kladde.app.memories

import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset

class MemoriesReturnPositionTest {
    private val anniversary = Anniversary(MonthDay.of(12, 10), LocalDate.of(2026, 12, 11), ZoneOffset.UTC)
    private val year = LocalDate.of(2019, 12, 10)

    @Test
    fun waitsForTheExactYearAndDoesNotClampToAnEarlyPartialRead() {
        val position = MemoriesReturnPosition()
        position.capture(year.toString(), 82)
        val anchor = checkNotNull(position.anchor)
        assertNull(anchor.target(emptyList(), journalFailed = false, loading = true))
        val newer = LocalDate.of(2021, 12, 10)
        assertNull(anchor.target(listOf(newer), journalFailed = false, loading = true))
        assertEquals(MemoriesScrollTarget(2, 82), anchor.target(listOf(newer, year), false, true))
        assertEquals(MemoriesScrollTarget(3, 82), anchor.target(listOf(newer, year), true, false))
        assertEquals(MemoriesScrollTarget(0, 0), anchor.target(listOf(newer), false, false))
        position.capture("header", 4)
        assertEquals(MemoriesScrollTarget(0, 4), position.anchor?.target(emptyList(), false, true))
    }

    @Test
    fun retainsTheCurrentVisitThroughChildAndClearsOnDateChangeCloseAndVaultClear() {
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(KladdeRoute.OnThisDay)
            }
        val positions = MemoriesReturnPositions()
        val first = positions.position(anniversary).also { it.capture(year.toString(), 32) }
        nav.navigate(KladdeRoute.EntryDetail("11111111-1111-4111-8111-111111111111"))
        assertTrue(nav.hasActiveMemoriesRoute())
        positions.retain(nav.hasActiveMemoriesRoute())
        nav.back()
        assertSame(first, positions.position(anniversary))

        val other = positions.position(anniversary.copy(day = MonthDay.of(12, 11)))
        assertNotSame(first, other)
        first.capture(year.toString(), 55) // late disposal of the old date is harmless
        assertNull(other.anchor)
        val fresh = positions.position(anniversary)
        assertNull(fresh.anchor)
        fresh.capture(year.toString(), 10)
        nav.back()
        assertFalse(nav.hasActiveMemoriesRoute())
        positions.retain(nav.hasActiveMemoriesRoute())
        assertNull(positions.position(anniversary).anchor)
        nav.navigate(KladdeRoute.OnThisDay)
        positions.position(anniversary).capture(year.toString(), 10)
        nav.setPrivateVisible(false)
        assertFalse(nav.hasActiveMemoriesRoute())
        positions.clear() // the unlocked binding itself closes at lock
        assertNull(positions.position(anniversary).anchor)
    }
}
