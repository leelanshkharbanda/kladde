package com.kladde.app.speech

import com.kladde.app.navigation.GuardedPicker
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineModelPickerHandoffTest {
    private val entryA = "12345678-1234-1234-1234-123456789abc"
    private val entryB = "abcdefab-cdef-cdef-cdef-abcdefabcdef"
    private val recording1 = "11111111-1111-1111-1111-111111111111"
    private val recording2 = "22222222-2222-2222-2222-222222222222"

    @Test
    fun guardedPickerDeliversModelSelectionOnlyAfterPrivateRouteBecomesVisibleAndConsumesOnce() {
        val entryRoute = KladdeRoute.EntryDetail(entryA)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(entryRoute)
            }
        val expectedVisit = nav.routeVisit.value
        val picker = GuardedPicker<String?>()
        val pickState = OfflineModelPickState<String>()
        val unlockedSession = Any()
        var currentSession: Any? = Any()
        var currentGeneration: String? = "gen-1"

        assertTrue(
            picker.begin { uri ->
                val session = currentSession ?: return@begin
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = expectedVisit,
                    currentSession = session,
                    currentGeneration = currentGeneration,
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = uri,
                )
            },
        )
        // Simulate lock + onStop() hiding private routes while picker is open.
        currentSession = null
        pickState.clear()
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-en.zip")
        picker.completeIfVisible(false)
        assertNull(pickState.pending)

        // Unlock completes with a fresh session for the same vault generation and same route visit.
        currentSession = unlockedSession
        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)

        val delivered =
            checkNotNull(
                pickState.currentFor(
                    session = unlockedSession,
                    generation = currentGeneration,
                    routeVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                ),
            )
        assertEquals("content://documents/vosk-en.zip", delivered.uri)
        assertEquals(entryA, delivered.entryId)
        assertEquals(recording1, delivered.linkedRecordingId)
        assertEquals(expectedVisit, delivered.routeVisit)

        // Multiple clip identity: pick stays scoped to recording1.
        assertFalse(delivered.linkedRecordingId == recording2)

        // Prune on the same route visit keeps the pending pick until EntryDetail finishes loading.
        pickState.prune(unlockedSession, currentGeneration, nav.routeVisit.value, isCurrentRoute = true)
        assertSame(delivered, pickState.pending)

        // Exact consumption clears the pick once.
        pickState.clearExact(delivered)
        assertNull(pickState.pending)
        assertNull(
            pickState.currentFor(
                session = unlockedSession,
                generation = currentGeneration,
                routeVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == entryRoute,
            ),
        )
    }

    @Test
    fun navigatingAwayAndReturningBeforeClipMountRejectsAndClearsOldPick() {
        val entryRoute = KladdeRoute.EntryDetail(entryA)
        val otherEntryRoute = KladdeRoute.EntryDetail(entryB)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(entryRoute)
            }
        val session = Any()
        val pickState = OfflineModelPickState<String>()
        val delivered =
            checkNotNull(
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = nav.routeVisit.value,
                    currentSession = session,
                    currentGeneration = "gen-1",
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = "content://documents/vosk-en.zip",
                ),
            )
        assertSame(delivered, pickState.pending)

        // Navigate away to Home and back synchronously before prune runs.
        nav.navigate(KladdeRoute.Home)
        nav.navigate(entryRoute)
        assertNull(
            pickState.currentFor(
                session = session,
                generation = "gen-1",
                routeVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == entryRoute,
            ),
        )
        pickState.prune(session, "gen-1", nav.routeVisit.value, isCurrentRoute = nav.visible.value.route == entryRoute)
        assertNull(pickState.pending)

        // Also cover push to another entry and Back to the original EntryDetail route.
        val second =
            checkNotNull(
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = nav.routeVisit.value,
                    currentSession = session,
                    currentGeneration = "gen-1",
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = "content://documents/vosk-en.zip",
                ),
            )
        nav.navigate(otherEntryRoute)
        nav.back()
        assertEquals(entryRoute, nav.visible.value.route)
        assertNull(
            pickState.currentFor(
                session = session,
                generation = "gen-1",
                routeVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == entryRoute,
            ),
        )
        pickState.prune(session, "gen-1", nav.routeVisit.value, isCurrentRoute = true)
        assertNull(pickState.pending)
        assertNotSame(delivered, second)
    }

    @Test
    fun sameEntryDifferentRecordingRouteRejectsAndClearsOldPick() {
        val recordingRoute1 = KladdeRoute.EntryRecording(entryA, recording1)
        val recordingRoute2 = KladdeRoute.EntryRecording(entryA, recording2)
        val detailRoute = KladdeRoute.EntryDetail(entryA)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(recordingRoute1)
            }
        val session = Any()
        val pickState = OfflineModelPickState<String>()

        assertNotNullPick(
            pickState.deliver(
                expectedGeneration = "gen-1",
                expectedRouteVisit = nav.routeVisit.value,
                currentSession = session,
                currentGeneration = "gen-1",
                currentRouteVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == recordingRoute1,
                entryId = entryA,
                linkedRecordingId = recording1,
                pack = VoskPack.English,
                uri = "content://documents/vosk-en.zip",
            ),
        )

        // Switching to another recording for the same entry invalidates the old pick immediately.
        nav.navigate(recordingRoute2)
        assertNull(
            pickState.currentFor(
                session = session,
                generation = "gen-1",
                routeVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == recordingRoute2,
            ),
        )
        pickState.prune(session, "gen-1", nav.routeVisit.value, isCurrentRoute = true)
        assertNull(pickState.pending)

        // Switching from EntryDetail(A) to EntryRecording(A, recording1) is also a different route visit.
        nav.navigate(detailRoute)
        assertNotNullPick(
            pickState.deliver(
                expectedGeneration = "gen-1",
                expectedRouteVisit = nav.routeVisit.value,
                currentSession = session,
                currentGeneration = "gen-1",
                currentRouteVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == detailRoute,
                entryId = entryA,
                linkedRecordingId = recording1,
                pack = VoskPack.German,
                uri = "content://documents/vosk-de.zip",
            ),
        )
        nav.navigate(recordingRoute1)
        assertNull(
            pickState.currentFor(
                session = session,
                generation = "gen-1",
                routeVisit = nav.routeVisit.value,
                isCurrentRoute = nav.visible.value.route == recordingRoute1,
            ),
        )
        pickState.prune(session, "gen-1", nav.routeVisit.value, isCurrentRoute = true)
        assertNull(pickState.pending)
    }

    @Test
    fun staleClearAndStaleSessionCloseCannotClearNewerSelectionEvenWithIdenticalFields() {
        val entryRoute = KladdeRoute.EntryDetail(entryA)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(entryRoute)
            }
        val session1 = Any()
        val session2 = Any()
        val pickState = OfflineModelPickState<String>()
        val visit = nav.routeVisit.value

        val oldPick =
            checkNotNull(
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = visit,
                    currentSession = session1,
                    currentGeneration = "gen-1",
                    currentRouteVisit = visit,
                    isCurrentRoute = true,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = "content://documents/vosk-en.zip",
                ),
            )
        val newPick =
            checkNotNull(
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = visit,
                    currentSession = session2,
                    currentGeneration = "gen-1",
                    currentRouteVisit = visit,
                    isCurrentRoute = true,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = "content://documents/vosk-en.zip",
                ),
            )
        assertEquals(oldPick, newPick)
        assertNotSame(oldPick, newPick)

        // Old callback with exact same field values cannot clear the newer instance.
        pickState.clearExact(oldPick)
        assertSame(newPick, pickState.pending)

        // Closing the previous session with the same generationId cannot clear the newer session's pick.
        pickState.clearForSession(session1)
        assertSame(newPick, pickState.pending)

        // Exact clear for the newer pick removes it.
        pickState.clearExact(newPick)
        assertNull(pickState.pending)
    }

    @Test
    fun cancellationDeliversToSameVisitAndClearsCleanly() {
        val entryRoute = KladdeRoute.EntryDetail(entryA)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(entryRoute)
            }
        val expectedVisit = nav.routeVisit.value
        val picker = GuardedPicker<String?>()
        val pickState = OfflineModelPickState<String>()
        val unlockedSession = Any()

        assertTrue(
            picker.begin { uri ->
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = expectedVisit,
                    currentSession = unlockedSession,
                    currentGeneration = "gen-1",
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = uri,
                )
            },
        )
        nav.setPrivateVisible(false)
        picker.receive(null)
        // Simulate biometric cancel before successful unlock.
        picker.completeIfVisible(false)
        assertNull(pickState.pending)

        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)
        val cancelled =
            checkNotNull(
                pickState.currentFor(unlockedSession, "gen-1", nav.routeVisit.value, nav.visible.value.route == entryRoute),
            )
        assertNull(cancelled.uri)
        pickState.clearExact(cancelled)
        assertNull(pickState.pending)
    }

    @Test
    fun staleGenerationExternalIntentAndDifferentRouteRejectBufferedPickerResult() {
        val entryRoute = KladdeRoute.EntryDetail(entryA)
        val otherRoute = KladdeRoute.EntryDetail(entryB)
        val nav =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(entryRoute)
            }
        val picker = GuardedPicker<String?>()
        val pickState = OfflineModelPickState<String>()
        val session1 = Any()
        val session2 = Any()
        var currentGeneration = "gen-1"
        val visitBeforeLock = nav.routeVisit.value

        // Stale vault generation after vault replacement drops the buffered result.
        assertTrue(
            picker.begin { uri ->
                pickState.deliver(
                    expectedGeneration = "gen-1",
                    expectedRouteVisit = visitBeforeLock,
                    currentSession = session2,
                    currentGeneration = currentGeneration,
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.English,
                    uri = uri,
                )
            },
        )
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-en.zip")
        currentGeneration = "gen-2"
        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)
        assertNull(pickState.pending)

        // External intent arriving for the same entry while locked changes routeVisit and drops the pick.
        val visitForIntent = nav.routeVisit.value
        assertTrue(
            picker.begin { uri ->
                pickState.deliver(
                    expectedGeneration = "gen-2",
                    expectedRouteVisit = visitForIntent,
                    currentSession = session2,
                    currentGeneration = currentGeneration,
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.German,
                    uri = uri,
                )
            },
        )
        nav.setPrivateVisible(false)
        nav.receive(entryRoute)
        picker.receive("content://documents/vosk-de.zip")
        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)
        assertNull(pickState.pending)

        // Navigating away from the entry route before delivery drops the buffered result.
        val visitBeforeOther = nav.routeVisit.value
        assertTrue(
            picker.begin { uri ->
                pickState.deliver(
                    expectedGeneration = "gen-2",
                    expectedRouteVisit = visitBeforeOther,
                    currentSession = session2,
                    currentGeneration = currentGeneration,
                    currentRouteVisit = nav.routeVisit.value,
                    isCurrentRoute = nav.visible.value.route == entryRoute,
                    entryId = entryA,
                    linkedRecordingId = recording1,
                    pack = VoskPack.German,
                    uri = uri,
                )
            },
        )
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-de.zip")
        nav.setPrivateVisible(true)
        nav.navigate(otherRoute)
        picker.completeIfVisible(true)
        assertNull(pickState.pending)

        // Prune drops an existing pick when session or generation changes.
        assertNotNullPick(
            pickState.deliver(
                expectedGeneration = "gen-2",
                expectedRouteVisit = nav.routeVisit.value,
                currentSession = session1,
                currentGeneration = "gen-2",
                currentRouteVisit = nav.routeVisit.value,
                isCurrentRoute = true,
                entryId = entryA,
                linkedRecordingId = recording1,
                pack = VoskPack.English,
                uri = "content://documents/vosk-en.zip",
            ),
        )
        pickState.prune(session1, "gen-3", nav.routeVisit.value, isCurrentRoute = true)
        assertNull(pickState.pending)

        assertFalse(canDeliverOfflineModelPick("gen-1", null, 1L, 1L, isCurrentRoute = true))
        assertFalse(canDeliverOfflineModelPick("gen-1", "gen-1", 1L, 2L, isCurrentRoute = true))
        assertFalse(canDeliverOfflineModelPick("gen-1", "gen-1", 1L, 1L, isCurrentRoute = false))
        assertTrue(canDeliverOfflineModelPick("gen-1", "gen-1", 1L, 1L, isCurrentRoute = true))
    }

    private fun assertNotNullPick(pick: OfflineModelPick<String>?) {
        assertTrue("Expected offline model pick to be delivered", pick != null)
    }
}
