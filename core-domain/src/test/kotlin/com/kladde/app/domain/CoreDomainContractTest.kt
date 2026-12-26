package com.kladde.app.domain

import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.normalizeDaySource
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreDomainContractTest {
    @Test
    fun navigationStateTracksOpaqueRoutesOnly(): Unit {
        val state = KladdeNavigationState()
        state.setPrivateVisible(true)
        state.navigate(KladdeRoute.DayDetail("2026-12-25"))
        // Non-UUID text must be rejected by RouteSanitizer.
        state.navigate(KladdeRoute.EntryDetail("entry-123"))
        assertEquals(KladdeRoute.DayDetail("2026-12-25"), state.visible.value.route)

        val validId = "00000000-0000-4000-8000-000000000123"
        state.navigate(KladdeRoute.EntryDetail(validId))
        assertEquals(KladdeRoute.EntryDetail(validId), state.visible.value.route)
        assertTrue(state.visible.value.canGoBack)
    }

    @Test
    fun dayWindowAndSourceNormalizationStayPureJvm(): Unit {
        val req = DayRequest(LocalDate.of(2026, 12, 25), ZoneId.of("UTC"), DayOwnerToken(), 1L)
        val ticket = DaySourceRequest(req, DaySource.WEATHER, 1L)
        val normalized = normalizeDaySource(ticket, DaySourceState.Empty)
        assertEquals(DaySourceState.Empty, normalized)
    }
}
