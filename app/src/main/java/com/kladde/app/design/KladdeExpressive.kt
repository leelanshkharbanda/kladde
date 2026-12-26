package com.kladde.app.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kladde.app.R
import kotlin.math.abs

@Immutable
internal data class SegmentedOption(
    val label: String,
    val icon: DesignIcon? = null,
    val selected: Boolean,
    val enabled: Boolean = true,
    val stateLabel: String? = null,
    val onSelect: () -> Unit,
)

private val segmentedThumbSpring =
    spring<Float>(
        dampingRatio = .90f,
        stiffness = 500f,
        visibilityThreshold = .001f,
    )

/**
 * Crisp stationery segmented toggle with a solid ink-pill thumb.
 * Keeps glyph/label contrast tied to actual thumb coverage during transit and reversal.
 * Supports RTL, 48 dp touch targets, disabled segments, and reduced motion.
 */
@Composable
internal fun KladdeSegmentedGlassToggle(
    options: List<SegmentedOption>,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val colors = KladdeTheme.colors
    val reduced = KladdeTheme.reducedMotion
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val selectedIndex = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    val slideState =
        animateFloatAsState(
            targetValue = selectedIndex.toFloat(),
            animationSpec = if (reduced) snap() else segmentedThumbSpring,
            label = "segmented_ink_thumb",
        )
    val trackShape = CircleShape
    val thumbShape = CircleShape

    BoxWithConstraints(
        modifier
            .clip(trackShape)
            .background(colors.raisedPanel, trackShape)
            .border(1.dp, colors.controlOutline.copy(alpha = 0.72f), trackShape)
            .padding(3.dp)
            .selectableGroup(),
    ) {
        val segmentWidth = maxWidth / options.size
        val segmentWidthPx = with(density) { segmentWidth.toPx() }
        val thumbPos = { if (reduced) selectedIndex.toFloat() else slideState.value }
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .width(segmentWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = (if (rtl) -segmentWidthPx else segmentWidthPx) * thumbPos()
                    }.clip(thumbShape)
                    .background(colors.mainText, thumbShape),
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, option ->
                val source = remember { MutableInteractionSource() }
                val basePath = remember { Path() }
                val overlayPath = remember { Path() }
                val baseFg = if (!option.enabled) colors.tertiaryText else colors.secondaryText
                val overlayFg = if (!option.enabled) colors.tertiaryText else colors.canvas
                val labelWeight = if (option.selected) FontWeight.SemiBold else FontWeight.Medium
                Box(
                    Modifier
                        .weight(1f)
                        .sizeIn(minHeight = KladdeSpacing.minTouchTarget)
                        .pressScale(source)
                        .kladdeFocusRing(thumbShape)
                        .clip(thumbShape)
                        .selectable(
                            selected = option.selected,
                            enabled = option.enabled,
                            interactionSource = source,
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (!option.selected && option.enabled) {
                                    if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    option.onSelect()
                                }
                            },
                        ).then(
                            if (option.stateLabel != null) {
                                Modifier.semantics { stateDescription = option.stateLabel }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                val pos = thumbPos()
                                val coverage = (1f - abs(pos - index)).coerceIn(0f, 1f)
                                if (coverage >= 0.999f) return@drawWithContent
                                if (coverage <= 0.001f) {
                                    drawContent()
                                    return@drawWithContent
                                }
                                basePath.setThumbRoundRect(index, pos, rtl, size)
                                clipPath(basePath, clipOp = ClipOp.Difference) {
                                    this@drawWithContent.drawContent()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        SegmentedOptionContent(
                            option = option,
                            fg = baseFg,
                            weight = labelWeight,
                        )
                    }
                    Box(
                        Modifier
                            .matchParentSize()
                            .clearAndSetSemantics {}
                            .drawWithContent {
                                val pos = thumbPos()
                                val coverage = (1f - abs(pos - index)).coerceIn(0f, 1f)
                                if (coverage <= 0.001f) return@drawWithContent
                                if (coverage >= 0.999f) {
                                    drawContent()
                                    return@drawWithContent
                                }
                                overlayPath.setThumbRoundRect(index, pos, rtl, size)
                                clipPath(overlayPath) {
                                    this@drawWithContent.drawContent()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        SegmentedOptionContent(
                            option = option,
                            fg = overlayFg,
                            weight = labelWeight,
                        )
                    }
                }
            }
        }
    }
}

private fun Path.setThumbRoundRect(
    index: Int,
    pos: Float,
    rtl: Boolean,
    size: Size,
) {
    val thumbStartX = if (rtl) (index - pos) * size.width else (pos - index) * size.width
    val radiusPx = minOf(size.width, size.height) * 0.5f
    val radius = CornerRadius(radiusPx, radiusPx)
    rewind()
    addRoundRect(
        RoundRect(
            left = thumbStartX,
            top = 0f,
            right = thumbStartX + size.width,
            bottom = size.height,
            cornerRadius = radius,
        ),
    )
}

@Composable
private fun SegmentedOptionContent(
    option: SegmentedOption,
    fg: Color,
    weight: FontWeight,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (option.icon != null) {
            DesignGlyph(option.icon, size = 15.dp, color = fg)
        }
        BasicText(
            text = option.label,
            style =
                KladdeTheme.typography.chip.copy(
                    color = fg,
                    fontWeight = weight,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Seven-day daybook stamp strip used inside the unfolded Today card.
 * Shares the exact mood-charm + pill-date visual grammar as the Month Calendar grid.
 */
@Composable
internal fun WeekMoodStampStrip(
    items: List<WeekStampItem>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = KladdeTheme.colors
    val weekdayStyle = KladdeTheme.typography.monoMeta.copy(fontSize = 10.sp)
    val dayNumStyle = KladdeTheme.typography.monoMeta.copy(fontSize = 11.sp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.chipBackground.copy(alpha = if (colors.isDark) 0.72f else 0.85f))
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .semantics { isTraversalGroup = true },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        items.forEachIndexed { index, item ->
            val status =
                when (val mark = item.mark) {
                    WeekStampMark.Unknown -> stringResource(R.string.feed_stamp_unknown)
                    WeekStampMark.Empty -> stringResource(R.string.feed_stamp_empty)
                    WeekStampMark.Unrated -> stringResource(R.string.feed_stamp_unrated)
                    is WeekStampMark.Rated -> stringResource(R.string.feed_stamp_mood, stringResource(moodLabelRes(mark.score)))
                }
            val summary = stringResource(R.string.feed_day_summary, item.spokenDate, status)
            Column(
                Modifier.weight(1f).clearAndSetSemantics {
                    contentDescription = summary
                    traversalIndex = index.toFloat()
                },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BasicText(
                    text = item.label,
                    style =
                        weekdayStyle.copy(
                            color = if (item.isActive) colors.mainText else colors.tertiaryText,
                            fontWeight = if (item.isActive) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    maxLines = 1,
                )
                Box(Modifier.height(22.dp), contentAlignment = Alignment.Center) {
                    when (val mark = item.mark) {
                        is WeekStampMark.Rated -> {
                            MoodFaceReactive(mark.score, size = 20.dp, announce = false)
                        }

                        WeekStampMark.Unrated -> {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.mainText),
                            )
                        }

                        WeekStampMark.Empty -> {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .border(1.dp, colors.moodRingMissing, CircleShape),
                            )
                        }

                        WeekStampMark.Unknown -> {
                            Unit
                        }
                    }
                }
                val chipBg =
                    when {
                        item.isActive -> colors.mainText
                        item.hasEntries -> colors.raisedPanel
                        else -> colors.wash.copy(alpha = 0.65f)
                    }
                val chipFg =
                    when {
                        item.isActive -> colors.canvas
                        item.hasEntries -> colors.mainText
                        else -> colors.tertiaryText
                    }
                Box(
                    Modifier
                        .sizeIn(minWidth = 26.dp, minHeight = 19.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(chipBg)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = item.dayNumber,
                        style =
                            dayNumStyle.copy(
                                color = chipFg,
                                fontWeight = if (item.isActive) FontWeight.Bold else FontWeight.Medium,
                            ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Perforated dotted notebook separator line.
 */
@Composable
internal fun KladdeDottedRule(modifier: Modifier = Modifier) {
    val color = KladdeTheme.colors.controlOutline.copy(alpha = if (KladdeTheme.colors.isDark) 0.52f else 0.72f)
    Box(
        modifier.fillMaxWidth().height(1.dp).drawWithCache {
            val stroke = 1.dp.toPx()
            val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()), 0f)
            val midY = size.height * 0.5f
            onDrawBehind {
                drawLine(
                    color = color,
                    start = Offset(0f, midY),
                    end = Offset(size.width, midY),
                    strokeWidth = stroke,
                    pathEffect = dash,
                )
            }
        },
    )
}

/**
 * Slim rounded mood-distribution spectrum bar (used in Calendar month headers).
 */
@Composable
internal fun MoodSpectrumBar(
    moodCounts: IntArray,
    modifier: Modifier = Modifier,
) {
    val total = moodCounts.sum()
    if (total <= 0) return
    val colors = KladdeTheme.colors
    Canvas(modifier.fillMaxWidth().height(4.dp).clearAndSetSemantics { }) {
        val gap = 3.dp.toPx()
        val nonZero = moodCounts.count { it > 0 }
        val usableW = (size.width - gap * (nonZero - 1).coerceAtLeast(0)).coerceAtLeast(1f)
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        var x = 0f
        for (mood in 1..5) {
            val c = moodCounts.getOrElse(mood - 1) { 0 }
            if (c <= 0) continue
            val w = (usableW * (c.toFloat() / total.toFloat())).coerceAtLeast(size.height)
            drawRoundRect(
                color = colors.moodFill(mood),
                topLeft = Offset(x, 0f),
                size = Size(w.coerceAtMost((size.width - x).coerceAtLeast(0f)), size.height),
                cornerRadius = radius,
            )
            x += w + gap
        }
    }
}
