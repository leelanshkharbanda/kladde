package com.kladde.app.speech

import com.kladde.app.navigation.GuardedPicker
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineModelPickerHandoffTest {
    @Test
    fun guardedPickerDeliversModelSelectionOnlyAfterPrivateRouteBecomesVisible() {
        val entryRoute = KladdeRoute.EntryDetail("12345678-1234-1234-1234-123456789abc")
        val nav = KladdeNavigationState().apply {
            setPrivateVisible(true)
            navigate(entryRoute)
        }
        val picker = GuardedPicker<String>()
        var currentGeneration = "gen-1"
        var delivered: String? = null

        assertTrue(
            picker.begin { uri ->
                if (canDeliverOfflineModelPick("gen-1", currentGeneration, nav.visible.value.route == entryRoute)) {
                    delivered = uri
                }
            },
        )
        // Simulate onStop() -> suspendPresentation() hiding private routes while picker is open.
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-en.zip")
        picker.completeIfVisible(false)
        assertNull(delivered)

        // Unlock completes and private route becomes visible again.
        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)
        assertEquals("content://documents/vosk-en.zip", delivered)
    }

    @Test
    fun staleGenerationIdOrDifferentRouteRejectsBufferedPickerResult() {
        val entryRoute = KladdeRoute.EntryDetail("12345678-1234-1234-1234-123456789abc")
        val otherRoute = KladdeRoute.EntryDetail("abcdefab-cdef-cdef-cdef-abcdefabcdef")
        val nav = KladdeNavigationState().apply {
            setPrivateVisible(true)
            navigate(entryRoute)
        }
        val picker = GuardedPicker<String>()
        var currentGeneration = "gen-1"
        var delivered: String? = null

        // Stale vault generation after vault replacement drops the buffered result.
        assertTrue(
            picker.begin { uri ->
                if (canDeliverOfflineModelPick("gen-1", currentGeneration, nav.visible.value.route == entryRoute)) {
                    delivered = uri
                }
            },
        )
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-en.zip")
        currentGeneration = "gen-2"
        nav.setPrivateVisible(true)
        picker.completeIfVisible(true)
        assertNull(delivered)

        // Navigating away from the entry route before delivery drops the buffered result.
        assertTrue(
            picker.begin { uri ->
                if (canDeliverOfflineModelPick("gen-2", currentGeneration, nav.visible.value.route == entryRoute)) {
                    delivered = uri
                }
            },
        )
        nav.setPrivateVisible(false)
        picker.receive("content://documents/vosk-de.zip")
        nav.setPrivateVisible(true)
        nav.navigate(otherRoute)
        picker.completeIfVisible(true)
        assertNull(delivered)

        assertFalse(canDeliverOfflineModelPick("gen-1", null, isCurrentRoute = true))
        assertFalse(canDeliverOfflineModelPick("gen-1", "gen-1", isCurrentRoute = false))
        assertTrue(canDeliverOfflineModelPick("gen-1", "gen-1", isCurrentRoute = true))
    }
}
