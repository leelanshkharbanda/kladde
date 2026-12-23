package com.kladde.app.widget

import com.kladde.app.navigation.ExternalJournalAction
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.RouteSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetContractTest {
    @Test fun repeatedCaptureLaunchesWaitForUnlockAndOpenOneComposer() {
        val navigation = KladdeNavigationState()
        repeat(3) {
            val route = checkNotNull(RouteSanitizer.fromExternalAction(ExternalJournalAction.NEW_ENTRY, null))
            navigation.receive(route)
            assertNull(navigation.visible.value.route)
        }

        val restored = KladdeNavigationState(navigation.save())
        assertNull(restored.visible.value.route)
        restored.setPrivateVisible(true)
        assertEquals(KladdeRoute.Composer, restored.visible.value.route)
        restored.receive(KladdeRoute.Composer)
        restored.back()
        assertEquals(KladdeRoute.Home, restored.visible.value.route)
        assertFalse(restored.visible.value.canGoBack)
    }

    @Test fun cancelledUnlockClearsCaptureWithoutOpeningAComposerOnLaterUnlock() {
        val navigation = KladdeNavigationState()
        navigation.receive(KladdeRoute.Composer)
        navigation.cancelPendingCapture()
        assertNull(navigation.visible.value.route)
        assertFalse(navigation.visible.value.canGoBack)
        navigation.setPrivateVisible(true)
        assertEquals(KladdeRoute.Home, navigation.visible.value.route)
    }

    @Test fun staleAndMissingWidgetTargetsBothResetTheProtectedHomeFeedAfterUnlock() {
        val stale = "17364605-aaf2-4d55-a755-f10a7da8d904"
        val route = RouteSanitizer.fromExternalAction(ExternalJournalAction.RECENT_ENTRIES, stale)
        assertEquals(KladdeRoute.Home, route)
        assertEquals(route, RouteSanitizer.fromExternalAction(ExternalJournalAction.RECENT_ENTRIES, null))
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_ENTRY", null))
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_ENTRY", "../old-journal.db"))

        val navigation =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(KladdeRoute.Search)
                setPrivateVisible(false)
                receive(checkNotNull(route))
            }
        assertEquals(0L, navigation.homeRevision.value)
        assertFalse(navigation.save().contains(stale))
        val restored = KladdeNavigationState(navigation.save())
        assertNull(restored.visible.value.route)
        assertEquals(0L, restored.homeRevision.value)
        restored.setPrivateVisible(true)
        assertEquals(KladdeRoute.Home, restored.visible.value.route)
        assertFalse(restored.visible.value.canGoBack)
        assertEquals(1L, restored.homeRevision.value)

        restored.receive(KladdeRoute.Home)
        assertEquals(2L, restored.homeRevision.value)
        assertFalse(restored.visible.value.canGoBack)
    }

    @Test fun cancellingAnUnopenedWidgetRouteKeepsThePriorDestinationAndFeedPosition() {
        val navigation =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(KladdeRoute.Search)
                setPrivateVisible(false)
                receive(checkNotNull(RouteSanitizer.fromExternalAction(ExternalJournalAction.RECENT_ENTRIES, null)))
                cancelPendingCapture()
            }
        assertNull(navigation.visible.value.route)
        assertEquals(0L, navigation.homeRevision.value)
        navigation.setPrivateVisible(true)
        assertEquals(KladdeRoute.Search, navigation.visible.value.route)
        assertEquals(0L, navigation.homeRevision.value)
    }

    @Test fun resizingChangesPlaceholderCapacityNotJournalContent() {
        assertEquals(1, protectedSlotCount(176f, 1f))
        assertEquals(1, protectedSlotCount(255f, 1f))
        assertEquals(2, protectedSlotCount(256f, 1f))
        assertEquals(1, protectedSlotCount(256f, 2f))
        assertEquals(1, protectedSlotCount(176f, 1f))
    }
}
