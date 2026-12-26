package com.kladde.app.composer

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Keep an ordinary resting draft scrollable without consuming half of Home. */
internal fun Modifier.homeDraftViewport(
    availableHeight: Dp,
    progress: () -> Float,
    ownedImeInset: () -> Int,
): Modifier =
    layout { measurable, constraints ->
        val minimum = 48.dp.toPx()
        val maxHeight =
            homeDraftViewportHeightPx(
                availableHeight.toPx(),
                ownedImeInset().toFloat(),
                progress(),
                112.dp.toPx(),
                minimum,
            ).coerceIn(constraints.minHeight, constraints.maxHeight)
        val minHeight = minimum.roundToInt().coerceIn(constraints.minHeight, maxHeight)
        val child = measurable.measure(constraints.copy(minHeight = minHeight, maxHeight = maxHeight))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }

/**
 * Insets and progress are read in the layout pass. Compensating for the current IME inset
 * keeps the opening limit monotonic toward the original half-viewport endpoint rather than
 * interpolating toward a changing target as the viewport shrinks under the keyboard.
 */
internal fun homeDraftViewportHeightPx(
    available: Float,
    ownedImeInset: Float,
    progress: Float,
    restingCap: Float,
    minimum: Float,
): Int {
    val fullHalf = (available + ownedImeInset) / 2f
    val cap = minOf(restingCap, fullHalf)
    val limit = cap + (fullHalf - cap) * progress.coerceIn(0f, 1f) - ownedImeInset / 2f
    return limit.coerceIn(minimum, (available / 2f).coerceAtLeast(minimum)).roundToInt()
}
