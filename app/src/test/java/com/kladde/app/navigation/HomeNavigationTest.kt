package com.kladde.app.navigation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeNavigationTest {
    @Test
    fun homeClearsThePreviousDestinationsAndRepeatedHomeIsIdempotent() {
        val nav = KladdeNavigationState().apply { setPrivateVisible(true) }
        nav.navigate(KladdeRoute.Search)
        nav.navigate(KladdeRoute.Settings)
        nav.navigate(KladdeRoute.Home)
        nav.navigate(KladdeRoute.Home)
        assertEquals(VisibleNavigation(KladdeRoute.Home, false), nav.visible.value)
        nav.back()
        assertEquals(VisibleNavigation(KladdeRoute.Home, false), nav.visible.value)
    }

    @Test
    fun recentEntriesWaitsUntilVisibleAndResetsEvenAfterRestoration() {
        val nav = KladdeNavigationState().apply { setPrivateVisible(true) }
        nav.navigate(KladdeRoute.Search)
        nav.setPrivateVisible(false)
        nav.receive(checkNotNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.RECENT_ENTRIES", null)))
        assertEquals(VisibleNavigation(null, true), nav.visible.value)
        val restored = KladdeNavigationState(nav.save())
        assertEquals(VisibleNavigation(null, true), restored.visible.value)
        restored.setPrivateVisible(true)
        assertEquals(VisibleNavigation(KladdeRoute.Home, false), restored.visible.value)

        nav.back()
        nav.setPrivateVisible(true)
        assertEquals(VisibleNavigation(KladdeRoute.Search, true), nav.visible.value)
    }

    @Test
    fun restoringAnOldInteriorHomeDiscardsOnlyHistoryBeforeTheLastHome() {
        // Older builds wrote the suffix after the implicit root, including interior Home visits.
        val legacy =
            buildJsonObject {
                put("stack", Json.encodeToJsonElement(listOf(KladdeRoute.Search, KladdeRoute.Home, KladdeRoute.Settings)))
                put("pending", JsonNull)
            }.toString()
        val nav = KladdeNavigationState(legacy).apply { setPrivateVisible(true) }
        assertEquals(VisibleNavigation(KladdeRoute.Settings, true), nav.visible.value)
        nav.back()
        assertEquals(VisibleNavigation(KladdeRoute.Home, false), nav.visible.value)
        val again = KladdeNavigationState(nav.save()).apply { setPrivateVisible(true) }
        assertEquals(VisibleNavigation(KladdeRoute.Home, false), again.visible.value)
    }
}
