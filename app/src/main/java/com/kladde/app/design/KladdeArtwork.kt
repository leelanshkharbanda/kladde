package com.kladde.app.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun moodLabelRes(mood: Int?): Int =
    when (mood) {
        1 -> R.string.mood_very_bad
        2 -> R.string.mood_bad
        3 -> R.string.mood_okay
        4 -> R.string.mood_good
        5 -> R.string.mood_very_good
        else -> R.string.mood_none
    }

@Composable
fun KladdeMark(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    tint: Color = Color.Transparent,
    glyphColor: Color = KladdeTheme.colors.secondaryText,
) {
    val leaf = painterResource(R.drawable.ic_launcher_foreground)
    val ink = remember(glyphColor) { ColorFilter.tint(glyphColor) }
    Canvas(modifier.size(size)) {
        val corner = this.size.minDimension * 0.24f
        drawRoundRect(tint, cornerRadius = CornerRadius(corner, corner))
        // The launcher reserves its outer 21dp for adaptive masks. The inline mark doesn't.
        scale(108f / 66f) { with(leaf) { draw(this@Canvas.size, colorFilter = ink) } }
    }
}

private val highlights =
    listOf(
        Color(0xFFDDDDE8),
        Color(0xFFB8D9FC),
        Color(0xFFAEEDF2),
        Color(0xFFC3EEAA),
        Color(0xFFFFC5A8),
    )

/**
 * Builds Kladde's five distinct tactile mood silhouettes so each mood is recognizable by both
 * shape and hue — from 14 dp calendar stamps up to 84 dp picker charms:
 * 1 (Very bad): slumped pebble pill-squircle
 * 2 (Bad): tactile rounded-square stamp
 * 3 (Okay): balanced geometric circle
 * 4 (Good): plump 4-lobe pillow squircle
 * 5 (Very good): joyful 8-scallop sunburst charm
 */
private object MoodSilhouetteCache {
    private val units: Array<Path> = Array(6) { mood -> buildUnitPath(mood) }

    fun scaled(
        mood: Int,
        cx: Float,
        cy: Float,
        radius: Float,
    ): Path {
        val out = Path()
        out.addPath(units[mood.coerceIn(0, 5)])
        out.transform(
            Matrix().apply {
                translate(cx, cy)
                scale(radius, radius)
            },
        )
        return out
    }

    private fun buildUnitPath(mood: Int): Path =
        Path().apply {
            when (mood) {
                1 -> {
                    val w = 1.92f
                    val h = 1.66f
                    val cr = 0.68f
                    addRoundRect(
                        RoundRect(
                            rect = Rect(-w / 2f, -h / 2f, w / 2f, h / 2f),
                            cornerRadius = CornerRadius(cr, cr),
                        ),
                    )
                }

                2 -> {
                    val side = 1.76f
                    val cr = 0.48f
                    addRoundRect(
                        RoundRect(
                            rect = Rect(-side / 2f, -side / 2f, side / 2f, side / 2f),
                            cornerRadius = CornerRadius(cr, cr),
                        ),
                    )
                }

                3 -> {
                    addOval(Rect(-0.92f, -0.92f, 0.92f, 0.92f))
                }

                4 -> {
                    val steps = 64
                    for (i in 0..steps) {
                        val theta = (i.toDouble() / steps) * 2.0 * PI
                        val r = (0.915 + 0.070 * cos(4.0 * (theta - PI / 4.0))).toFloat()
                        val x = r * cos(theta).toFloat()
                        val y = r * sin(theta).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }

                5 -> {
                    val steps = 80
                    for (i in 0..steps) {
                        val theta = (i.toDouble() / steps) * 2.0 * PI
                        val r = (0.91 + 0.082 * cos(8.0 * theta)).toFloat()
                        val x = r * cos(theta).toFloat()
                        val y = r * sin(theta).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }

                else -> {
                    addOval(Rect(-0.92f, -0.92f, 0.92f, 0.92f))
                }
            }
        }
}

internal val MoodCharmSpring =
    spring<Float>(
        dampingRatio = 0.88f,
        stiffness = 480f,
        visibilityThreshold = 0.001f,
    )

@Composable
fun MoodFace(
    mood: Int,
    modifier: Modifier = Modifier,
    size: Dp = KladdeSpacing.moodFace,
    selected: Boolean = false,
    announce: Boolean = true,
) {
    val reduced = KladdeTheme.reducedMotion
    val activation =
        animateFloatAsState(
            targetValue = if (selected && !reduced) 1f else 0f,
            animationSpec = if (reduced) snap() else MoodCharmSpring,
            label = "MoodZoom",
        )
    MoodFaceReactive(
        mood = mood,
        modifier = modifier,
        size = size,
        selected = selected,
        announce = announce,
        activation =
            if (reduced) {
                null
            } else {
                { activation.value }
            },
    )
}

@Composable
internal fun MoodFaceReactive(
    mood: Int,
    modifier: Modifier = Modifier,
    size: Dp = KladdeSpacing.moodFace,
    selected: Boolean = false,
    announce: Boolean = true,
    activation: (() -> Float)? = null,
) {
    val colors = KladdeTheme.colors
    val solid = KladdeTheme.preferSolidPanels
    val label = if (announce) stringResource(moodLabelRes(mood)) else null
    val core = colors.moodFill(mood)
    val ringColor = colors.moodRingColor(mood)
    val ink = colors.moodInk
    val interactive = selected || activation != null
    Spacer(
        modifier
            .size(size)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
            .then(
                if (activation == null) {
                    Modifier
                } else {
                    Modifier.graphicsLayer {
                        val amount = activation()
                        scaleX = 1f + 0.10f * amount
                        scaleY = scaleX
                    }
                },
            ).drawWithCache {
                val d = this.size.minDimension
                val r = d / 2f
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f
                val shapePath = MoodSilhouetteCache.scaled(mood, cx, cy, r)
                val haloPath = if (interactive) MoodSilhouetteCache.scaled(mood, cx, cy, r * 1.09f) else null
                val sheen =
                    if (solid) {
                        null
                    } else {
                        Brush.radialGradient(
                            listOf(highlights.getOrNull(mood - 1) ?: core, core, lerp(core, Color.Black, .08f)),
                            Offset(cx - d * .16f, cy - d * .20f),
                            d * .80f,
                        )
                    }
                val rim = if (solid) null else Stroke(1.dp.toPx().coerceAtMost(d * .045f))
                val smile =
                    Path().apply {
                        val y =
                            when (mood) {
                                1 -> .645f
                                2 -> .635f
                                3 -> .60f
                                4 -> .575f
                                else -> .565f
                            }
                        val depth =
                            when (mood) {
                                1 -> -.22f
                                2 -> -.12f
                                4 -> .16f
                                5 -> .30f
                                else -> 0f
                            }
                        val w = if (mood == 5) .16f else .125f
                        moveTo(cx - d * w, cy - r + d * y)
                        quadraticTo(cx, cy - r + d * (y + depth), cx + d * w, cy - r + d * y)
                        if (mood == 5) close()
                    }
                val pen = Stroke((.042f * d).coerceAtLeast(1.dp.toPx()), cap = StrokeCap.Round)
                val thermalGlow =
                    if (interactive && !solid) {
                        Brush.radialGradient(
                            listOf(
                                core.copy(alpha = if (colors.isDark) .46f else .40f),
                                core.copy(alpha = if (colors.isDark) .16f else .14f),
                                core.copy(alpha = 0f),
                            ),
                            center = Offset(cx, cy),
                            radius = r * 1.48f,
                        )
                    } else {
                        null
                    }
                val halo = if (interactive) Stroke(2.dp.toPx()) else null
                val eyeR = (d * .042f).coerceAtLeast(1.dp.toPx())
                val eyeY = cy - r + d * (if (mood == 1) .46f else .44f)
                val eyeDx = d * .115f
                onDrawBehind {
                    if (interactive) {
                        val amount = (activation?.invoke() ?: if (selected) 1f else 0f).coerceIn(0f, 1f)
                        if (amount > 0.001f) {
                            if (thermalGlow != null) {
                                drawCircle(
                                    thermalGlow,
                                    radius = r * 1.48f,
                                    center = Offset(cx, cy),
                                    alpha = amount,
                                )
                            }
                            if (haloPath != null && halo != null) {
                                drawPath(haloPath, ringColor, alpha = amount, style = halo)
                            }
                        }
                    }
                    if (solid || sheen == null || rim == null) {
                        drawPath(shapePath, color = core)
                    } else {
                        drawPath(shapePath, brush = sheen)
                        drawPath(shapePath, Color.White.copy(alpha = .38f), style = rim)
                    }
                    drawCircle(ink, eyeR, Offset(cx - eyeDx, eyeY))
                    drawCircle(ink, eyeR, Offset(cx + eyeDx, eyeY))
                    drawPath(smile, ink, style = if (mood == 5) Fill else pen)
                }
            },
    )
}

@Composable
fun MoodRing(
    morningMood: Int?,
    middayMood: Int?,
    eveningMood: Int?,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    strokeWidth: Dp = 3.dp,
    isToday: Boolean = false,
    hasActivityWithoutMood: Boolean = false,
) {
    val colors = KladdeTheme.colors
    val density = androidx.compose.ui.platform.LocalDensity.current
    val stroke = remember(density, strokeWidth) { Stroke(with(density) { strokeWidth.toPx() }, cap = StrokeCap.Round) }
    val outline = remember(density) { Stroke(with(density) { 1.2.dp.toPx() }) }
    Canvas(modifier = modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        val inset = if (isToday) strokePx * 1.9f else strokePx / 2f + 1f
        val diameter = (this.size.minDimension - inset * 2f).coerceAtLeast(4f)
        val topLeft = Offset((this.size.width - diameter) / 2f, (this.size.height - diameter) / 2f)
        val arcSize = Size(diameter, diameter)

        if (isToday) {
            drawCircle(
                color = colors.secondaryText,
                radius = (this.size.minDimension - strokePx) / 2f,
                style = outline,
            )
        }

        if (hasActivityWithoutMood && morningMood == null && middayMood == null && eveningMood == null) {
            drawCircle(
                color = colors.mainText,
                radius = 1.5.dp.toPx(),
                center = Offset(center.x, center.y + diameter * 0.30f),
            )
        }
        val gapDeg = 14f
        val sweepDeg = 120f - gapDeg
        val arcStroke = stroke
        for (index in 0..2) {
            val mood =
                when (index) {
                    0 -> morningMood
                    1 -> middayMood
                    else -> eveningMood
                }
            val start = -90f + index * 120f + gapDeg / 2f
            val color = colors.moodRingColor(mood ?: 0)
            val missing = mood == null || mood !in 1..5
            val count = if (missing) 2 else 1
            for (part in 0 until count) {
                drawArc(
                    color = color,
                    startAngle = start + part * sweepDeg / count,
                    sweepAngle = if (missing) sweepDeg / count - gapDeg else sweepDeg,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = arcStroke,
                )
            }
        }
    }
}
