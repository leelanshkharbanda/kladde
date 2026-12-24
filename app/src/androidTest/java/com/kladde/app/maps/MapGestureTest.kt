package com.kladde.app.maps

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MapGestureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val store = MapCameraStore()
    private val marker get() = rule.onNodeWithContentDescription("Anchor", substring = true)

    private fun openMap() {
        store.saveCamera(MapScope.Journal, MapCamera(0, 0, 8f))
        val points = listOf(MapPoint("p", 0, 2_812_500, "Anchor", "2026-10-21"))
        rule.setContent {
            KladdeTheme {
                MapScreenContent(MapScope.Journal, points, false, cameraStore = store, onClose = {})
            }
        }
    }

    @Test fun offCenterPinchKeepsTheMarkerBetweenTheFingers() {
        openMap()
        val before = marker.fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput {
            val radius = Offset(20.dp.toPx(), 0f)
            down(0, before - radius)
            down(1, before + radius)
            updatePointerTo(0, before - radius * 2f)
            updatePointerTo(1, before + radius * 2f)
            move()
            up(1)
            up(0)
        }
        val after = marker.fetchSemanticsNode().boundsInRoot.center
        rule.runOnIdle { assertEquals(9f, store.cameraFor(MapScope.Journal)!!.zoom, 0.001f) }
        assertEquals(before.x, after.x, 2f)
        assertEquals(before.y, after.y, 2f)
    }

    @Test fun panAppliesEveryMoveBeforeTheNextFrame() {
        openMap()
        val before = marker.fetchSemanticsNode().boundsInRoot.center
        val dx = with(rule.density) { 24.dp.toPx() }
        rule.mainClock.autoAdvance = false
        try {
            rule.onRoot().performTouchInput {
                down(before)
                moveBy(Offset(-dx, 0f), delayMillis = 1)
                moveBy(Offset(-dx, 0f), delayMillis = 1)
                moveBy(Offset(dx, 0f), delayMillis = 1)
                moveBy(Offset(-dx, 0f), delayMillis = 1)
                up()
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        val after = marker.fetchSemanticsNode().boundsInRoot.center
        assertEquals(before.x - 2f * dx, after.x, 2f)
        assertEquals(before.y, after.y, 2f)
    }
}
