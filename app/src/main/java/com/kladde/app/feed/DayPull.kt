package com.kladde.app.feed

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Velocity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val DayPullReturnSpring =
    spring<Float>(
        dampingRatio = 0.92f,
        stiffness = 420f,
        visibilityThreshold = 0.25f,
    )

@Stable
internal class DayPull(
    private val density: Float,
    private val atStart: () -> Boolean,
    private val thresholdFeedback: () -> Unit,
    private val scope: CoroutineScope,
    private val reducedMotion: () -> Boolean = { false },
) : NestedScrollConnection {
    var offset by mutableFloatStateOf(0f)
        private set
    var expanded by mutableStateOf(false)
        private set
    private var rawPull = 0f
    private var returning: Job? = null
    private var returnToken = 0
    private var crossed = false
    private var recaptureLock = false
    private var startedAwayFromTop = false

    private val thresholdPx: Float get() = 44f * density
    private val maxPullPx: Float get() = 84f * density
    private val resistancePx: Float get() = 96f * density
    private val maxFollowSpeedPx: Float get() = 320f * density
    private val maxReturnSpeedPx: Float get() = 760f * density

    val progress: Float
        get() = (offset / thresholdPx).coerceIn(0f, 1f)

    fun toggle() {
        expanded = !expanded
    }

    private fun rubberBand(raw: Float): Float {
        if (raw <= 0f) return 0f
        return maxPullPx * (raw / (raw + resistancePx))
    }

    // Closed-form first derivative d(offset)/d(rawPull) = (M - y)^2 / (M * R) at visual offset y.
    private fun rubberSlope(visualOffset: Float): Float {
        val remaining = (maxPullPx - visualOffset.coerceIn(0f, maxPullPx)).coerceAtLeast(0f)
        return (remaining * remaining) / (maxPullPx * resistancePx)
    }

    private fun invertRubberBand(visualOffset: Float): Float {
        val clamped = visualOffset.coerceIn(0f, maxPullPx - 0.5f)
        if (clamped <= 0f) return 0f
        return resistancePx * clamped / (maxPullPx - clamped)
    }

    private fun currentTravel(): Float = if (returning == null && rawPull > 0f) rawPull else invertRubberBand(offset)

    private fun move(dy: Float) {
        if (returning != null || (offset > 0f && rawPull == 0f)) {
            // Invert the rubber band at its current visual position when caught in flight.
            rawPull = invertRubberBand(offset)
            returning?.cancel()
            returning = null
            recaptureLock = offset >= thresholdPx
            crossed = false
        }
        rawPull = (rawPull + dy).coerceAtLeast(0f)
        offset = rubberBand(rawPull)
        if (offset < thresholdPx * 0.88f) {
            crossed = false
            recaptureLock = false
        } else if (!crossed && !recaptureLock && offset >= thresholdPx) {
            crossed = true
            thresholdFeedback()
        }
    }

    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        // Returning to the first row is a scroll, even if the last delta overshoots it.
        if (!atStart()) startedAwayFromTop = true
        if (offset <= 0f || available.y >= 0f) return Offset.Zero
        val consumed = available.y.coerceAtLeast(-currentTravel())
        move(consumed)
        return Offset(0f, consumed)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0f || !atStart() ||
            startedAwayFromTop || consumed.y > 0f
        ) {
            return Offset.Zero
        }
        move(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        startedAwayFromTop = false
        val shouldToggle = crossed && offset >= thresholdPx * .88f
        crossed = false
        recaptureLock = false
        rawPull = 0f
        val startOffset = offset
        if (startOffset <= 0f) return Velocity.Zero
        if (shouldToggle) toggle()
        val token = ++returnToken
        returning?.cancel()
        if (reducedMotion()) {
            returning = null
            offset = 0f
            return Velocity(0f, available.y)
        }
        // Convert raw finger velocity (px/s) across the rubber-band slope into visual offset velocity (px/s).
        val initialVelocity =
            (rubberSlope(startOffset) * available.y)
                .coerceIn(-maxReturnSpeedPx, maxFollowSpeedPx)
        returning =
            scope.launch {
                try {
                    animate(
                        initialValue = startOffset,
                        targetValue = 0f,
                        initialVelocity = initialVelocity,
                        animationSpec = DayPullReturnSpring,
                    ) { value, _ ->
                        offset = value.coerceIn(0f, maxPullPx - 0.5f)
                    }
                    offset = 0f
                } finally {
                    if (returnToken == token) {
                        returning = null
                    }
                }
            }
        return Velocity(0f, available.y)
    }
}

@Composable
internal fun rememberDayPull(
    list: LazyListState,
    key: Any,
): DayPull {
    val density = LocalDensity.current.density
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val tactile by rememberUpdatedState(LocalTactile.current)
    val reduced by rememberUpdatedState(KladdeTheme.reducedMotion)
    return remember(key, list, density, haptics) {
        DayPull(
            density = density,
            atStart = { !list.canScrollBackward },
            thresholdFeedback = {
                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            },
            scope = scope,
            reducedMotion = { reduced },
        )
    }
}
