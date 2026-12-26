package com.kladde.app.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import kotlin.math.sqrt

@Composable
fun MoodChoices(
    selectedMood: Int?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val moods = 1..5
    BoxWithConstraints(
        modifier.fillMaxWidth().selectableGroup().semantics {
            collectionInfo = CollectionInfo(rowCount = moods.count(), columnCount = 1)
            isTraversalGroup = true
        },
    ) {
        val asList = maxWidth < 200.dp || LocalDensity.current.fontScale >= 1.3f
        val rows = moods.chunked(if (asList) 1 else 2)
        val upperInset = if (asList) 0.dp else (maxWidth * 0.16f).coerceAtMost((maxWidth - 184.dp) / 2f)
        val cells = remember(asList) { mutableMapOf<Int, LayoutCoordinates>() }
        var grid by remember(asList) { mutableStateOf<LayoutCoordinates?>(null) }
        val commit by rememberUpdatedState(onSelect)
        val current by rememberUpdatedState(selectedMood)
        val reduced = KladdeTheme.reducedMotion
        val hysteresisPx = with(LocalDensity.current) { 8.dp.toPx() }
        var preview by remember(asList) { mutableStateOf<Int?>(null) }
        // Only take horizontal intent. The sheet keeps vertical scroll and dismiss.
        val scrub =
            if (asList) {
                Modifier
            } else {
                Modifier
                    .onPlaced { grid = it }
                    .pointerInput(tactile, haptic, hysteresisPx) {
                        fun previewAt(point: Offset) {
                            val parent = grid ?: return
                            if (!parent.isAttached) return
                            val inBounds = point.x in 0f..size.width.toFloat() && point.y in 0f..size.height.toFloat()
                            val currentActive = preview ?: current
                            val nearest =
                                if (inBounds) {
                                    var bestMood: Int? = null
                                    var bestDistSq = Float.POSITIVE_INFINITY
                                    var activeDistSq = Float.POSITIVE_INFINITY
                                    for ((moodKey, cell) in cells) {
                                        if (!cell.isAttached) continue
                                        val center = Offset(cell.size.width / 2f, cell.size.height / 2f)
                                        val distSq = (parent.localPositionOf(cell, center) - point).getDistanceSquared()
                                        if (moodKey == currentActive) activeDistSq = distSq
                                        if (distSq < bestDistSq) {
                                            bestDistSq = distSq
                                            bestMood = moodKey
                                        }
                                    }
                                    if (
                                        bestMood != null &&
                                        currentActive != null &&
                                        bestMood != currentActive &&
                                        activeDistSq.isFinite() &&
                                        sqrt(bestDistSq) + hysteresisPx >= sqrt(activeDistSq)
                                    ) {
                                        currentActive
                                    } else {
                                        bestMood
                                    }
                                } else {
                                    null
                                }
                            if (tactile && nearest != null && nearest != currentActive) {
                                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                            preview = nearest
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val start =
                                awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                                    ?: return@awaitEachGesture
                            try {
                                previewAt(start.position)
                                val released =
                                    drag(start.id) { change ->
                                        change.consume()
                                        previewAt(change.position)
                                    }
                                if (released) preview?.let(commit)
                            } finally {
                                preview = null
                            }
                        }
                    }
            }
        Column(modifier = scrub, verticalArrangement = Arrangement.spacedBy(KladdeSpacing.rowGroup)) {
            rows.forEachIndexed { index, row ->
                val inset = if (index == 0) upperInset else 0.dp
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = inset),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { mood ->
                        val label = stringResource(moodLabelRes(mood))
                        val choose = stringResource(R.string.choose_mood_action, label)
                        val source = remember { MutableInteractionSource() }
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .onPlaced { cells[mood] = it }
                                    .staggeredEntrance(mood - 1, delayStepMs = 14L)
                                    .pressScale(source)
                                    .sizeIn(minWidth = KladdeSpacing.minTouchTarget, minHeight = KladdeSpacing.minTouchTarget)
                                    .kladdeFocusRing(RoundedCornerShape(16.dp))
                                    .semantics { onClick(label = choose, action = null) }
                                    .selectable(
                                        interactionSource = source,
                                        indication = null,
                                        selected = mood == selectedMood,
                                        role = Role.RadioButton,
                                        onClick = {
                                            if (tactile && mood != selectedMood) {
                                                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            }
                                            onSelect(mood)
                                        },
                                    ).clearAndSetSemantics {
                                        text = AnnotatedString(label)
                                        val ordinal = mood - moods.first
                                        collectionItemInfo =
                                            CollectionItemInfo(
                                                rowIndex = ordinal,
                                                rowSpan = 1,
                                                columnIndex = 0,
                                                columnSpan = 1,
                                            )
                                        traversalIndex = ordinal.toFloat()
                                    },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(KladdeSpacing.compact),
                        ) {
                            val active = (preview ?: selectedMood) == mood
                            val activation =
                                animateFloatAsState(
                                    targetValue = if (active && !reduced) 1f else 0f,
                                    animationSpec = if (reduced) snap() else MoodCharmSpring,
                                    label = "MoodCharmActivation",
                                )
                            val activationProvider: (() -> Float)? =
                                if (reduced) {
                                    null
                                } else {
                                    { activation.value }
                                }
                            Box {
                                MoodFaceReactive(
                                    mood = mood,
                                    modifier = Modifier.moodLift(mood, activationProvider).padding(vertical = 10.dp),
                                    selected = active,
                                    announce = false,
                                    activation = activationProvider,
                                )
                                if (mood == selectedMood) {
                                    val colors = KladdeTheme.colors
                                    Canvas(Modifier.align(Alignment.TopEnd).padding(top = 6.dp).size(20.dp)) {
                                        drawCircle(colors.mainText)
                                        val w = size.width
                                        val checkStart = Offset(w * .27f, w * .51f)
                                        val checkMiddle = Offset(w * .43f, w * .67f)
                                        val checkEnd = Offset(w * .73f, w * .35f)
                                        drawLine(colors.canvas, checkStart, checkMiddle, 1.8.dp.toPx(), StrokeCap.Round)
                                        drawLine(colors.canvas, checkMiddle, checkEnd, 1.8.dp.toPx(), StrokeCap.Round)
                                    }
                                }
                            }
                            BasicText(
                                text = label.uppercase(),
                                style =
                                    KladdeTheme.typography.monoMeta.copy(
                                        color = KladdeTheme.colors.moodRingColor(mood),
                                        textAlign = TextAlign.Center,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.moodLift(
    mood: Int,
    activation: (() -> Float)?,
): Modifier {
    val tint = KladdeTheme.colors.moodFill(mood)
    val solid = KladdeTheme.preferSolidPanels
    if (activation == null) return this
    return graphicsLayer {
        val lift = activation()
        translationY = -5.dp.toPx() * lift
        rotationZ = (mood - 3) * 3f * lift
    }.drawWithCache {
        val radius = size.minDimension * .86f
        val light = Brush.radialGradient(listOf(tint.copy(alpha = .44f), tint.copy(alpha = 0f)), radius = radius)
        onDrawBehind {
            val lift = activation().coerceIn(0f, 1f)
            if (!solid && lift > 0.001f) drawCircle(light, radius, alpha = lift)
        }
    }
}
