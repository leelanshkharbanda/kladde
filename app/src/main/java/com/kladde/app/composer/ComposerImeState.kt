package com.kladde.app.composer

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kladde.app.design.KladdeSprings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Minimal IME-coupled expansion state for the composer.
 * Progress is read directly from snapshot-backed WindowInsets inside layout/draw phases so
 * dock height, focus rim, moment pill, and @/# shortcuts track the exact same frame as the IME
 * above the visible navigation bar floor (matching FeedScreen.safeDrawingPadding()).
 */
@OptIn(ExperimentalLayoutApi::class)
@Stable
internal class ComposerImeState(
    private val ime: WindowInsets,
    private val imeSource: WindowInsets,
    private val imeTarget: WindowInsets,
    private val navBars: WindowInsets,
    private val density: Density,
) {
    /** Fallback progress used only when no docked soft IME drives bottom insets. */
    val fallback = Animatable(0f)
    private val fallbackOpenPx: Int = with(density) { 280.dp.roundToPx() }.coerceAtLeast(1)

    var lastOpenPx by mutableIntStateOf(0)
    var imeOwned by mutableStateOf(false)
    var isClosing by mutableStateOf(false)
    var isImeMoving by mutableStateOf(false)

    var sawTarget: Boolean = false

    fun effectiveImePx(): Int = (ime.getBottom(density) - navBars.getBottom(density)).coerceAtLeast(0)

    fun effectiveSourcePx(): Int = (imeSource.getBottom(density) - navBars.getBottom(density)).coerceAtLeast(0)

    fun effectiveTargetPx(): Int = (imeTarget.getBottom(density) - navBars.getBottom(density)).coerceAtLeast(0)

    fun rawImePx(): Int = ime.getBottom(density).coerceAtLeast(0)

    fun rawSourcePx(): Int = imeSource.getBottom(density).coerceAtLeast(0)

    fun rawTargetPx(): Int = imeTarget.getBottom(density).coerceAtLeast(0)

    fun isSoftImeActive(): Boolean = rawImePx() > 0 || rawSourcePx() != rawTargetPx()

    /**
     * Pure snapshot read safe in layout, draw, and derivedStateOf.
     * Unrelated IMEs (sheetOwnsIme == true) never drive composer UI.
     */
    fun resolveProgress(
        focused: Boolean,
        sheetOwnsIme: Boolean,
        keepFocusWhileHidden: Boolean,
    ): Float {
        if (sheetOwnsIme) return 0f
        val nav = navBars.getBottom(density)
        val current = (ime.getBottom(density) - nav).coerceAtLeast(0)
        val source = (imeSource.getBottom(density) - nav).coerceAtLeast(0)
        val target = (imeTarget.getBottom(density) - nav).coerceAtLeast(0)
        val animating = source != target
        // Track our owned soft IME through descent even after focus clears (e.g. Save / tap outside).
        if ((focused || imeOwned) && (current > 0 || (imeOwned && animating))) {
            val denom = maxOf(source, target, lastOpenPx, current).takeIf { it > 0 } ?: fallbackOpenPx
            return (current.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
        }
        if (imeOwned && (isClosing || keepFocusWhileHidden || !focused)) return 0f
        return fallback.value.coerceIn(0f, 1f)
    }
}

private data class ImeFrameInput(
    val focused: Boolean,
    val sheetOwnsIme: Boolean,
    val keepFocus: Boolean,
    val reducedMotion: Boolean,
    val isImeVisible: Boolean,
    val hasHardKeyboard: Boolean,
    val current: Int,
    val source: Int,
    val target: Int,
    val rawCurrent: Int,
    val rawSource: Int,
    val rawTarget: Int,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberComposerImeState(
    focused: Boolean,
    sheetOwnsIme: Boolean,
    keepFocusWhileHidden: Boolean,
    reducedMotion: Boolean,
    onImeDismissed: () -> Unit,
): ComposerImeState {
    val ime = WindowInsets.ime
    val imeSource = WindowInsets.imeAnimationSource
    val imeTarget = WindowInsets.imeAnimationTarget
    val navBars = WindowInsets.navigationBars
    val imeVisible = WindowInsets.isImeVisible
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val hasHardKeyboard =
        config.keyboard != Configuration.KEYBOARD_NOKEYS &&
            config.keyboard != Configuration.KEYBOARD_UNDEFINED &&
            config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    val state =
        remember(ime, imeSource, imeTarget, navBars, density) {
            ComposerImeState(ime, imeSource, imeTarget, navBars, density)
        }
    val latestFocused by rememberUpdatedState(focused)
    val latestSheetOwns by rememberUpdatedState(sheetOwnsIme)
    val latestKeepFocus by rememberUpdatedState(keepFocusWhileHidden)
    val latestReducedMotion by rememberUpdatedState(reducedMotion)
    val latestImeVisible by rememberUpdatedState(imeVisible)
    val latestHasHardKeyboard by rememberUpdatedState(hasHardKeyboard)
    val latestOnDismissed by rememberUpdatedState(onImeDismissed)

    // Single IME coordinator: directly scrubs owned soft IME insets above the nav bar floor for
    // visual progress, keeps focus alive until raw ime.getBottom reaches 0 and dismissal settles,
    // and triggers fallback only after confirmation frames with no inset/target.
    LaunchedEffect(state) {
        var prevEffective = state.effectiveImePx()
        var prevRaw = state.rawImePx()
        var rawClosing = false
        var fallbackJob: Job? = null
        var fallbackTarget: Float? = null
        var confirmJob: Job? = null
        var dismissJob: Job? = null

        fun cancelConfirm() {
            confirmJob?.cancel()
            confirmJob = null
        }

        fun cancelDismiss() {
            dismissJob?.cancel()
            dismissJob = null
        }

        suspend fun resetFallback() {
            fallbackJob?.cancel()
            fallbackJob = null
            fallbackTarget = 0f
            if (state.fallback.value != 0f) state.fallback.snapTo(0f)
        }

        suspend fun animateFallback(
            target: Float,
            reduced: Boolean,
        ) {
            if (reduced) {
                fallbackJob?.cancel()
                fallbackJob = null
                fallbackTarget = target
                if (state.fallback.value != target) state.fallback.snapTo(target)
            } else if (fallbackTarget != target) {
                fallbackJob?.cancel()
                fallbackTarget = target
                fallbackJob = launch { state.fallback.animateTo(target, KladdeSprings.fluid) }
            }
        }

        fun scheduleDismiss(keepFocus: Boolean) {
            if (keepFocus) {
                cancelDismiss()
                state.isClosing = false
                state.isImeMoving = false
                return
            }
            if (dismissJob != null) return
            state.isClosing = true
            state.isImeMoving = true
            dismissJob =
                launch {
                    // Confirm raw IME stays dismissed across frame boundaries (guards predictive-back cancel / handoff).
                    repeat(2) { withFrameNanos { } }
                    val stillDismissed =
                        latestFocused && !latestSheetOwns && !latestKeepFocus &&
                            state.imeOwned &&
                            state.rawImePx() == 0 &&
                            state.rawTargetPx() == 0 &&
                            state.rawSourcePx() == state.rawTargetPx() &&
                            !latestImeVisible
                    dismissJob = null
                    if (stillDismissed) {
                        rawClosing = false
                        latestOnDismissed()
                    }
                }
        }

        snapshotFlow {
            ImeFrameInput(
                focused = latestFocused,
                sheetOwnsIme = latestSheetOwns,
                keepFocus = latestKeepFocus,
                reducedMotion = latestReducedMotion,
                isImeVisible = latestImeVisible,
                hasHardKeyboard = latestHasHardKeyboard,
                current = state.effectiveImePx(),
                source = state.effectiveSourcePx(),
                target = state.effectiveTargetPx(),
                rawCurrent = state.rawImePx(),
                rawSource = state.rawSourcePx(),
                rawTarget = state.rawTargetPx(),
            )
        }.collect { input ->
            val animating = input.source != input.target
            val rawAnimating = input.rawSource != input.rawTarget
            val prevBefore = prevEffective
            val prevRawBefore = prevRaw
            prevEffective = input.current
            prevRaw = input.rawCurrent

            if (!input.focused || input.sheetOwnsIme) {
                cancelConfirm()
                cancelDismiss()
                rawClosing = false
                val finishingOwned =
                    !input.sheetOwnsIme && state.imeOwned &&
                        (input.current > 0 || animating || input.rawCurrent > 0 || rawAnimating)
                if (finishingOwned) {
                    state.isClosing =
                        when {
                            rawAnimating -> input.rawTarget < input.rawSource
                            animating -> input.target < input.source
                            input.rawCurrent != prevRawBefore -> input.rawCurrent < prevRawBefore
                            else -> input.current <= prevBefore
                        }
                    state.isImeMoving = true
                    resetFallback()
                } else {
                    state.imeOwned = false
                    state.isClosing = false
                    state.isImeMoving = false
                    if (input.sheetOwnsIme || prevBefore > 0 || state.fallback.value == 0f) {
                        resetFallback()
                    } else {
                        animateFallback(0f, input.reducedMotion)
                    }
                }
                return@collect
            }

            if (input.current > 0 || (state.imeOwned && (animating || input.rawCurrent > 0 || rawAnimating))) {
                cancelConfirm()
                cancelDismiss()
                state.imeOwned = true
                resetFallback()
                if (animating) {
                    state.sawTarget = true
                    state.lastOpenPx = maxOf(state.lastOpenPx, input.source, input.target, input.current)
                } else if ((state.sawTarget && input.current == input.target) || input.current > state.lastOpenPx) {
                    state.lastOpenPx = input.current
                }
                rawClosing =
                    when {
                        rawAnimating -> input.rawTarget < input.rawSource
                        input.rawCurrent < prevRawBefore -> true
                        input.rawCurrent > prevRawBefore -> false
                        else -> rawClosing
                    }
                state.isClosing =
                    when {
                        rawAnimating -> input.rawTarget < input.rawSource
                        animating -> input.target < input.source
                        input.rawCurrent < prevRawBefore -> true
                        input.rawCurrent > prevRawBefore -> false
                        input.current < prevBefore -> true
                        input.current > prevBefore -> false
                        else -> state.isClosing
                    }
                when {
                    !rawAnimating && !animating && input.rawCurrent > 0 && input.current >= state.lastOpenPx -> {
                        state.isClosing = false
                        state.isImeMoving = false
                    }

                    else -> {
                        state.isImeMoving = true
                    }
                }
                if (!state.sawTarget && !animating && !rawAnimating && input.current > 0 && input.current < state.lastOpenPx) {
                    val settledHeight = input.current
                    confirmJob =
                        launch {
                            var stable = true
                            repeat(2) {
                                withFrameNanos { }
                                if (state.effectiveImePx() != settledHeight) stable = false
                            }
                            if (stable) {
                                state.lastOpenPx = settledHeight
                                state.isClosing = false
                                state.isImeMoving = false
                            }
                            confirmJob = null
                        }
                }
                return@collect
            }

            if (state.imeOwned) {
                cancelConfirm()
                resetFallback()
                val rawSettledClosed = input.rawCurrent == 0 && input.rawTarget == 0 && !rawAnimating
                val wasClosingOrOpen = prevRawBefore > 0 || prevBefore > 0 || rawClosing || state.isClosing
                if (rawSettledClosed && wasClosingOrOpen && !input.isImeVisible) {
                    scheduleDismiss(input.keepFocus)
                } else if (rawSettledClosed && !wasClosingOrOpen) {
                    cancelDismiss()
                    rawClosing = false
                    state.isClosing = false
                    state.isImeMoving = false
                } else {
                    cancelDismiss()
                }
                return@collect
            }

            // No soft IME inset arrived yet: cancel fallback immediately on any incoming target.
            cancelDismiss()
            rawClosing = false
            state.isClosing = false
            state.isImeMoving = false
            if (animating || rawAnimating || (!input.isImeVisible && !input.hasHardKeyboard)) {
                cancelConfirm()
                if (!animating && !rawAnimating && state.fallback.value > 0f) {
                    animateFallback(0f, input.reducedMotion)
                } else {
                    resetFallback()
                }
            } else if (confirmJob == null && fallbackTarget != 1f) {
                val waitFrames = if (input.isImeVisible) 4 else 14
                confirmJob =
                    launch {
                        repeat(waitFrames) { withFrameNanos { } }
                        val noInsetArrived =
                            latestFocused && !latestSheetOwns &&
                                !state.imeOwned &&
                                (latestImeVisible || latestHasHardKeyboard) &&
                                state.effectiveImePx() == 0 &&
                                state.rawImePx() == 0 &&
                                state.rawSourcePx() == state.rawTargetPx()
                        if (noInsetArrived) {
                            animateFallback(1f, latestReducedMotion)
                        }
                        confirmJob = null
                    }
            }
        }
    }

    return state
}
