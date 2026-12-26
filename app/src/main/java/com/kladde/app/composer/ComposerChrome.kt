package com.kladde.app.composer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import kotlin.math.roundToInt

@Composable
internal fun ComposerMomentPill(
    label: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
    quiet: Boolean = false,
) {
    val colors = KladdeTheme.colors
    MetadataPill(
        label = label,
        modifier = modifier,
        backgroundColor = if (quiet) Color.Transparent else colors.chipBackground,
        contentColor = colors.secondaryText,
        leading = { DesignGlyph(DesignIcon.Calendar, size = 13.dp, color = colors.secondaryText) },
        onClick = onClick,
    )
}

@Composable
internal fun ComposerInlineReceipt(onView: (() -> Unit)?) {
    val colors = KladdeTheme.colors
    val reduced = KladdeTheme.reducedMotion
    val progress = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(progress) {
        if (!reduced) progress.animateTo(1f, tween(140, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)))
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Canvas(Modifier.size(14.dp)) {
                val start = Offset(size.width * .12f, size.height * .52f)
                val middle = Offset(size.width * .39f, size.height * .78f)
                val end = Offset(size.width * .89f, size.height * .23f)
                val p = progress.value
                val first = (p / .36f).coerceIn(0f, 1f)
                val second = ((p - .36f) / .64f).coerceIn(0f, 1f)
                if (first > 0f) {
                    drawLine(
                        colors.accentInk,
                        start,
                        start + (middle - start) * first,
                        strokeWidth = 1.7.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                if (second > 0f) {
                    drawLine(
                        colors.accentInk,
                        middle,
                        middle + (end - middle) * second,
                        strokeWidth = 1.7.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            Text(
                stringResource(R.string.composer_saved),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = KladdeTheme.typography.secondary,
                color = colors.secondaryText,
            )
        }
        if (onView != null) {
            TextButton(onClick = onView, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.composer_view_entry))
            }
        }
    }
}

private fun lerpInt(
    start: Int,
    stop: Int,
    fraction: Float,
): Int = (start + (stop - start) * fraction).roundToInt()

/**
 * Measures full static endpoints so the @ / # capsule never causes a discrete wrap/unwrap jump
 * mid-transition at any screen width, RTL direction, or font scale.
 */
@Composable
internal fun ComposerToolbarLayout(
    horizontalGap: Dp,
    verticalGap: Dp,
    progress: () -> Float,
    left: @Composable () -> Unit,
    shortcuts: (@Composable () -> Unit)?,
    right: @Composable () -> Unit,
) {
    Layout(
        contents = listOf(left, shortcuts ?: {}, right),
        modifier = Modifier.fillMaxWidth().clipToBounds(),
    ) { (leftMeasurables, shortcutMeasurables, rightMeasurables), constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val maxWidth = constraints.maxWidth
        val hGap = horizontalGap.roundToPx()
        val vGap = verticalGap.roundToPx()
        val l = leftMeasurables.first().measure(childConstraints)
        val r = rightMeasurables.first().measure(childConstraints)
        val s = shortcutMeasurables.firstOrNull()?.measure(childConstraints)
        val p = progress().coerceIn(0f, 1f)
        val width = maxWidth.coerceIn(constraints.minWidth, maxWidth)

        if (s == null) {
            if (l.width + r.width <= maxWidth) {
                val h = maxOf(l.height, r.height)
                layout(width, h) {
                    l.placeRelative(0, (h - l.height) / 2)
                    r.placeRelative((maxWidth - r.width).coerceAtLeast(0), (h - r.height) / 2)
                }
            } else {
                val h = l.height + vGap + r.height
                layout(width, h) {
                    l.placeRelative(0, 0)
                    r.placeRelative(0, l.height + vGap)
                }
            }
        } else {
            val allInline = l.width + hGap + s.width + r.width <= maxWidth
            val leftShortcutFit = l.width + hGap + s.width <= maxWidth
            val leftRightFit = l.width + r.width <= maxWidth
            when {
                allInline -> {
                    val h0 = maxOf(l.height, r.height)
                    val h1 = maxOf(h0, s.height)
                    val h = lerpInt(h0, h1, p)
                    layout(width, h) {
                        l.placeRelative(0, (h - l.height) / 2)
                        s.placeRelative(l.width + (hGap * p).roundToInt(), (h - s.height) / 2)
                        r.placeRelative((maxWidth - r.width).coerceAtLeast(0), (h - r.height) / 2)
                    }
                }

                leftShortcutFit && leftRightFit -> {
                    // Interpolate continuously between [left ... right] (1 row at p=0) and
                    // [left + @/#] / [right] (2 rows at p=1, matching the original FlowRow).
                    val h0 = maxOf(l.height, r.height)
                    val line1H = maxOf(l.height, s.height)
                    val h1 = line1H + vGap + r.height
                    val h = lerpInt(h0, h1, p)
                    layout(width, h) {
                        l.placeRelative(0, lerpInt((h0 - l.height) / 2, (line1H - l.height) / 2, p))
                        s.placeRelative(
                            l.width + (hGap * p).roundToInt(),
                            lerpInt((h0 - s.height) / 2, (line1H - s.height) / 2, p),
                        )
                        r.placeRelative(
                            lerpInt((maxWidth - r.width).coerceAtLeast(0), 0, p),
                            lerpInt((h0 - r.height) / 2, line1H + vGap, p),
                        )
                    }
                }

                leftShortcutFit -> {
                    val h0 = l.height + vGap + r.height
                    val line1H = maxOf(l.height, s.height)
                    val h1 = line1H + vGap + r.height
                    val h = lerpInt(h0, h1, p)
                    layout(width, h) {
                        l.placeRelative(0, lerpInt(0, (line1H - l.height) / 2, p))
                        s.placeRelative(
                            l.width + (hGap * p).roundToInt(),
                            lerpInt(0, (line1H - s.height) / 2, p),
                        )
                        r.placeRelative(0, lerpInt(l.height + vGap, line1H + vGap, p))
                    }
                }

                leftRightFit -> {
                    val line1H = maxOf(l.height, r.height)
                    val extraH = ((vGap + s.height) * p).roundToInt()
                    val h = line1H + extraH
                    layout(width, h) {
                        l.placeRelative(0, (line1H - l.height) / 2)
                        r.placeRelative((maxWidth - r.width).coerceAtLeast(0), (line1H - r.height) / 2)
                        s.placeRelative(0, h - s.height)
                    }
                }

                else -> {
                    val extraH = ((vGap + s.height) * p).roundToInt()
                    val h = l.height + extraH + vGap + r.height
                    layout(width, h) {
                        l.placeRelative(0, 0)
                        s.placeRelative(0, l.height + extraH - s.height)
                        r.placeRelative(0, l.height + extraH + vGap)
                    }
                }
            }
        }
    }
}

/**
 * Single stable callsite hosting the editor (so BasicTextField is never recreated when collapse
 * toggles while focused). When [morphActive] and [prompt] are provided, interpolates height
 * between the compact prompt and full composer in the layout phase while keeping tall retained
 * drafts monotonically shrinking on close.
 */
@Composable
internal fun ComposerMorphLayout(
    morphActive: Boolean,
    progress: () -> Float,
    isClosing: () -> Boolean,
    editor: @Composable () -> Unit,
    prompt: (@Composable () -> Unit)?,
) {
    val stableOpenHeight = remember { IntArray(1) }
    Layout(
        contents = listOf(editor, prompt ?: {}),
        modifier = Modifier.fillMaxWidth().clipToBounds(),
    ) { (editorMeasurables, promptMeasurables), constraints ->
        val childConstraints = constraints.copy(minHeight = 0)
        val e = editorMeasurables.first().measure(childConstraints)
        val pr = if (morphActive) promptMeasurables.firstOrNull()?.measure(childConstraints) else null
        if (pr == null) {
            stableOpenHeight[0] = e.height
            layout(e.width.coerceIn(constraints.minWidth, constraints.maxWidth), e.height) {
                e.placeRelative(0, 0)
            }
        } else {
            val p = progress().coerceIn(0f, 1f)
            val closing = isClosing()
            if (!closing || stableOpenHeight[0] == 0) {
                stableOpenHeight[0] = e.height
            }
            val targetEditorH =
                if (closing && stableOpenHeight[0] > 0) {
                    minOf(e.height, stableOpenHeight[0])
                } else {
                    e.height
                }
            val height =
                (pr.height + (targetEditorH - pr.height) * p)
                    .roundToInt()
                    .coerceIn(0, constraints.maxHeight)
            val width = maxOf(e.width, pr.width).coerceIn(constraints.minWidth, constraints.maxWidth)
            layout(width, height) {
                // Always keep the editor placed so focus/IME requests work reliably at p = 0.
                e.placeRelative(0, height - e.height)
                if (p < 0.999f) {
                    pr.placeRelative(0, (height - pr.height) / 2)
                }
            }
        }
    }
}
