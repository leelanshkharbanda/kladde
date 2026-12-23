package com.kladde.app.gallery

import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceStatus
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

class GalleryContractTest {
    private val zone = ZoneId.of("America/New_York")
    private val owner = DayOwnerToken()
    private val spring = DayRequest(LocalDate.of(2024, 3, 10), zone, owner, 1)
    private val fall = DayRequest(LocalDate.of(2024, 11, 3), zone, owner, 2)

    @Test
    fun savedLocalDayHasHalfOpenBoundsOnBothDstTransitions() {
        assertEquals(23L, Duration.between(spring.window.start, spring.window.endExclusive).toHours())
        assertEquals(25L, Duration.between(fall.window.start, fall.window.endExclusive).toHours())
        for (day in listOf(spring, fall)) {
            val start = day.window.start.toEpochMilli()
            val end = day.window.endExclusive.toEpochMilli()
            val row = GalleryRow("external_primary", 3, start, 1)
            assertEquals(
                day.window.start,
                row.photo(day.window)?.dayRow()?.time.let {
                    (it as com.kladde.app.day.DayEventTime.At).instant
                },
            )
            assertNull(row.copy(takenMs = start - 1).photo(day.window))
            assertNull(row.copy(takenMs = end).photo(day.window))
            assertTrue(row.copy(takenMs = end - 1).photo(day.window) != null)
            assertNull(row.copy(takenMs = null).photo(day.window))
            assertNull(row.copy(takenMs = 0).photo(day.window))
            assertNull(row.copy(takenMs = -1).photo(day.window))
        }
    }

    @Test
    fun providerSubsetKeepsItsTwoAuthorizedRowsAndDoesNotCollapseEqualIdsOnDifferentVolumes() {
        val taken = spring.window.start.toEpochMilli()
        val rows = listOf(GalleryRow("abcd-4321", 8, taken, 11), GalleryRow("external_primary", 8, taken, 14))
        val ready = projectGalleryPage(spring, 8, GalleryAccess.SELECTED, null, rows) as GalleryResult.Ready
        assertEquals(GalleryAccess.SELECTED, ready.access)
        assertEquals(
            listOf(
                DaySourceId(DaySource.LIBRARY_PHOTOS, "abcd-4321", "8"),
                DaySourceId(DaySource.LIBRARY_PHOTOS, "external_primary", "8"),
            ),
            ready.photos.map { it.dayRow().id },
        )
        assertNull(ready.next)
        assertEquals(DaySourceState.Empty, projectGalleryPage(spring, 8, GalleryAccess.SELECTED, null, emptyList()).dayState())
        assertEquals(GalleryResult.Unavailable, projectGalleryPage(spring, 8, GalleryAccess.SELECTED, null, null))
    }

    @Test
    fun pagesUseStrictStableKeysAndRetireOldDayOwnerOrGrant() {
        val rows = (1L..53L).map { GalleryRow("external_primary", it, spring.window.start.toEpochMilli(), it) }
        val first = projectGalleryPage(spring, 3, GalleryAccess.FULL, null, rows.take(49)) as GalleryResult.Ready
        assertEquals((1L..48L).toList(), first.photos.map { it.id.id })
        val next = checkNotNull(first.next)
        assertTrue(next.isCurrent(spring, 3))
        assertFalse(next.isCurrent(spring.copy(owner = DayOwnerToken()), 3))
        assertFalse(next.isCurrent(fall, 3))
        assertFalse(next.isCurrent(spring.copy(generation = 4), 3))
        assertFalse(next.isCurrent(spring, 4))
        val second = projectGalleryPage(spring, 3, GalleryAccess.FULL, next.after, rows.drop(48)) as GalleryResult.Ready
        assertEquals((49L..53L).toList(), second.photos.map { it.id.id })
        assertNull(second.next)
        assertEquals(GalleryResult.Unavailable, projectGalleryPage(spring, 3, GalleryAccess.FULL, next.after, rows.take(49)))
    }

    @Test
    fun readableRevisionBumpsReuseObserverAndPermissionLossRetiresIt() =
        runBlocking<Unit> {
            val state = MutableStateFlow(SourceStatus(true, SourceAccess.READY, 1))
            val registrations = Channel<String>(Channel.UNLIMITED)
            val rendered = Channel<GalleryResult>(Channel.UNLIMITED)
            val observing =
                launch {
                    observeGalleryPages(state, changes = {
                        flow {
                            registrations.send("registered")
                            try {
                                emit(Unit)
                                awaitCancellation()
                            } finally {
                                registrations.trySend("removed")
                            }
                        }
                    }, load = {
                        val access = if (state.value.access == SourceAccess.PARTIAL) GalleryAccess.SELECTED else GalleryAccess.FULL
                        GalleryResult.Ready(access, emptyList(), null)
                    }).collect { rendered.send(it) }
                }
            try {
                withTimeout(3_000) {
                    assertEquals("registered", registrations.receive())
                    while (rendered.receive() != GalleryResult.Ready(GalleryAccess.FULL, emptyList(), null)) Unit
                    state.value = SourceStatus(true, SourceAccess.PARTIAL, 2)
                    while (rendered.receive() != GalleryResult.Ready(GalleryAccess.SELECTED, emptyList(), null)) Unit
                    assertFalse(registrations.tryReceive().isSuccess)
                    state.value = SourceStatus(true, SourceAccess.REVOKED, 3)
                    while (rendered.receive() != GalleryResult.Denied) Unit
                    assertEquals("removed", registrations.receive())
                }
            } finally {
                observing.cancelAndJoin()
            }
        }
}
