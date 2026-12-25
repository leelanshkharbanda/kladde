package com.kladde.app.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun Modifier.staggeredEntrance(
    index: Int,
    delayStepMs: Long = 18L,
): Modifier {
    if (KladdeTheme.reducedMotion) return this
    val settled = rememberSaveable(index) { mutableStateOf(false) }
    val progress = remember(index) { Animatable(if (settled.value) 1f else 0f) }
    LaunchedEffect(index) {
        if (!settled.value) {
            settled.value = true
            val stiffness = 480f - index.coerceIn(0, 4) * 20f
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = .89f, stiffness = stiffness, visibilityThreshold = .001f),
            )
        }
    }
    return graphicsLayer {
        val p = progress.value.coerceIn(0f, 1f)
        alpha = .55f + .45f * p
        translationY = (1f - progress.value) * 5.dp.toPx()
    }
}
