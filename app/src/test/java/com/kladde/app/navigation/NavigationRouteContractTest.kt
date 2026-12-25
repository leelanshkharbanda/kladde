package com.kladde.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationRouteContractTest {
    @Test
    fun backupAndRestoreKeepScreenshotProtectionWhenJournalScreenshotsAreAllowed() {
        assertTrue(KladdeRoute.Backup.blocksScreenshots(allowJournalScreenshots = true))
        assertTrue(KladdeRoute.Restore.blocksScreenshots(allowJournalScreenshots = true))
        assertTrue((null as KladdeRoute?).blocksScreenshots(allowJournalScreenshots = true))
        assertFalse(KladdeRoute.Home.blocksScreenshots(allowJournalScreenshots = true))
        assertTrue(KladdeRoute.Home.blocksScreenshots(allowJournalScreenshots = false))
    }

    @Test
    fun lockedExternalDestinationRestoresSafelyAndOpensOnce() {
        val target = KladdeRoute.EntryDetail("12345678-1234-1234-1234-123456789abc")
        val nav = KladdeNavigationState()
        nav.receive(
            checkNotNull(
                RouteSanitizer.fromExternalAction(
                    "com.kladde.app.action.OPEN_ENTRY",
                    "12345678-1234-1234-1234-123456789ABC",
                ),
            ),
        )
        nav.receive(target)
        assertNull(nav.visible.value.route)
        val restored = KladdeNavigationState(nav.save())
        assertNull(restored.visible.value.route)

        restored.setPrivateVisible(true)
        assertEquals(target, restored.visible.value.route)
        restored.setPrivateVisible(false)
        assertNull(restored.visible.value.route)
        restored.setPrivateVisible(true)
        assertEquals(target, restored.visible.value.route)
        restored.back()
        assertEquals(KladdeRoute.Home, restored.visible.value.route)
        assertFalse(restored.visible.value.canGoBack)
    }

    @Test
    fun openExternalActionRoutesImmediatelyAndLockedBackDiscardsPending() {
        val nav = KladdeNavigationState()
        nav.receive(KladdeRoute.Composer)
        assertTrue(nav.visible.value.canGoBack)
        nav.back()
        nav.setPrivateVisible(true)
        assertEquals(KladdeRoute.Home, nav.visible.value.route)
        nav.receive(KladdeRoute.DayDetail("2026-10-21"))
        assertEquals(KladdeRoute.DayDetail("2026-10-21"), nav.visible.value.route)
        nav.back()
        assertEquals(KladdeRoute.Home, nav.visible.value.route)
    }

    @Test
    fun steppingBetweenDaysKeepsTheCalendarAsBackTargetAndIgnoresOldActions() {
        val nav = KladdeNavigationState()
        val origin = KladdeRoute.DayDetail("2028-02-28")
        val leap = KladdeRoute.DayDetail("2028-02-29")
        val march = KladdeRoute.DayDetail("2028-03-01")
        nav.setPrivateVisible(true)
        nav.navigate(KladdeRoute.Calendar)
        nav.navigate(origin)
        nav.moveDay(origin, leap)
        assertEquals(leap, nav.visible.value.route)
        nav.moveDay(origin, march)
        assertEquals(leap, nav.visible.value.route)
        nav.moveDay(leap, march)
        val restored = KladdeNavigationState(nav.save())
        assertNull(restored.visible.value.route)
        restored.moveDay(march, leap)
        restored.setPrivateVisible(true)
        assertEquals(march, restored.visible.value.route)
        restored.back()
        assertEquals(KladdeRoute.Calendar, restored.visible.value.route)
    }

    @Test
    fun onlyKnownActionsAndSafeRouteValuesSurviveState() {
        assertEquals(
            KladdeRoute.DayDetail("2028-02-29"),
            RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_DAY", "2028-02-29"),
        )
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_DAY", "2026-02-29"))
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_ENTRY", "content://fixture/private"))
        assertNull(RouteSanitizer.fromExternalAction("unknown", null))
        val nav = KladdeNavigationState()
        nav.receive(KladdeRoute.EntryDetail("synthetic private marker"))
        assertFalse(nav.save().contains("synthetic private marker"))
        nav.setPrivateVisible(true)
        assertEquals(KladdeRoute.Home, nav.visible.value.route)
    }

    @Test
    fun onlyAnInternalValidEditRouteCanReturnToTheSameDetail() {
        val id = "12345678-1234-1234-1234-123456789abc"
        val detail = KladdeRoute.EntryDetail(id)
        val edit = KladdeRoute.EntryEdit(id)
        val nav = KladdeNavigationState()
        nav.navigate(edit)
        assertNull(nav.visible.value.route)
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.EDIT_ENTRY", id))

        nav.setPrivateVisible(true)
        assertEquals(KladdeRoute.Home, nav.visible.value.route)
        nav.navigate(detail)
        nav.navigate(KladdeRoute.EntryEdit("synthetic private text"))
        assertEquals(detail, nav.visible.value.route)
        assertFalse(nav.save().contains("synthetic private text"))
        nav.navigate(edit)

        val restored = KladdeNavigationState(nav.save())
        assertNull(restored.visible.value.route)
        restored.setPrivateVisible(true)
        assertEquals(edit, restored.visible.value.route)
        restored.back()
        assertEquals(detail, restored.visible.value.route)
        restored.back()
        assertEquals(KladdeRoute.Home, restored.visible.value.route)
    }

    @Test
    fun pickerResultWaitsForReturnToPrivateWindowAndDispatchesOnce() {
        val results = mutableListOf<String>()
        val picker = GuardedPicker<String>()
        assertTrue(picker.begin { results += it })
        assertFalse(picker.begin { results += it })
        picker.receive("selected")
        picker.receive("duplicate")
        picker.completeIfVisible(false)
        assertEquals(emptyList<String>(), results)
        picker.completeIfVisible(true)
        picker.completeIfVisible(true)
        assertEquals(listOf("selected"), results)
        assertTrue(picker.begin { results += it })
        picker.receive("stale")
        picker.clear()
        picker.completeIfVisible(true)
        assertEquals(listOf("selected"), results)
    }

    @Test
    fun abandonedPickerDrainsItsOldCallbackBeforeAnotherLaunch() {
        val results = mutableListOf<String>()
        val picker = GuardedPicker<String>()
        assertTrue(picker.begin { results += it })
        picker.clear()
        picker.clear()
        assertFalse(picker.begin { results += it })
        picker.receive("old result")
        picker.completeIfVisible(true)
        assertEquals(emptyList<String>(), results)

        assertTrue(picker.begin { results += it })
        picker.receive("new result")
        picker.completeIfVisible(true)
        picker.completeIfVisible(true)
        assertEquals(listOf("new result"), results)
    }

    @Test
    fun aSynchronousLaunchFailureCanBeRetriedWithoutWaitingForAResult() {
        val results = mutableListOf<String>()
        val picker = GuardedPicker<String>()
        assertTrue(picker.begin { error("Failed launch callback must not run") })
        picker.launchFailed()

        assertTrue(picker.begin { results += it })
        picker.receive("retry result")
        picker.completeIfVisible(true)
        assertEquals(listOf("retry result"), results)
    }
}
