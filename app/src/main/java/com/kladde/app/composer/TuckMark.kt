package com.kladde.app.composer

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.LayoutDirection
import kotlin.random.Random

// A single length of coral cloth, bent over a short plum-colored return. Draw in 96-unit space.
private val Fold = Path().apply {
    moveTo(11f, 52f)
    cubicTo(10f, 43f, 17f, 32f, 28f, 26f)
    cubicTo(42f, 18f, 63f, 13f, 71f, 18f)
    cubicTo(77f, 21f, 81f, 31f, 83f, 39f)
    cubicTo(85f, 47f, 81f, 53f, 73f, 56f)
    cubicTo(57f, 62f, 43f, 64f, 32f, 73f)
    cubicTo(26f, 78f, 21f, 77f, 18f, 71f)
    cubicTo(15f, 65f, 12f, 58f, 11f, 52f)
    close()
}
private val Return = Path().apply {
    moveTo(53f, 43f)
    cubicTo(60f, 39f, 78f, 34f, 82f, 40f)
    cubicTo(86f, 47f, 89f, 58f, 87f, 68f)
    cubicTo(86f, 73f, 82f, 77f, 77f, 75f)
    lineTo(67f, 71f)
    cubicTo(64f, 70f, 63f, 77f, 60f, 80f)
    cubicTo(55f, 85f, 49f, 81f, 47f, 75f)
    cubicTo(43f, 63f, 46f, 50f, 53f, 43f)
    close()
}
private val Selvage = Path().apply {
    moveTo(18f, 46f)
    cubicTo(26f, 32f, 54f, 22f, 67f, 23f)
}
private val Pile = Array(2) { shade ->
    val rng = Random(38 + shade)
    Path().apply {
        repeat(325) {
            val x = rng.nextFloat() * 96f
            val y = rng.nextFloat() * 84f
            moveTo(x, y)
            relativeLineTo(1.25f + rng.nextFloat() * 1.2f, -1f - rng.nextFloat() * 1.8f)
        }
    }
}

@Composable
internal fun TuckMark(unfold: () -> Float, modifier: Modifier = Modifier) {
    Spacer(modifier.drawWithCache {
        val nap = Brush.linearGradient(
            0f to Color(0xFFFFAF9A), .30f to Color(0xFFFF7D7B), .61f to Color(0xFFF75A70),
            .83f to Color(0xFFDF3F66), 1f to Color(0xFFAA3059),
            start = Offset(32f, 17f), end = Offset(55f, 69f),
        )
        val reverse = Brush.linearGradient(
            listOf(Color(0xFF6F244E), Color(0xFF9E3C67), Color(0xFFC76B89)),
            start = Offset(63f, 48f), end = Offset(71f, 82f),
        )
        val topLight = Brush.radialGradient(
            listOf(Color(0xFFFFCAB4).copy(alpha = .58f), Color(0xFFFFCAB4).copy(alpha = 0f)),
            center = Offset(34f, 33f), radius = 37f,
        )
        val foldShade = Brush.radialGradient(
            listOf(Color(0xFF421732).copy(alpha = .8f), Color(0xFF421732).copy(alpha = 0f)),
            center = Offset(65f, 48f), radius = 28f,
        )
        val pileStroke = Stroke(width = .65f, cap = StrokeCap.Round)
        val seam = Stroke(width = 1.3f, cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.8f, 3f)))
        val unit = size.minDimension / 96f
        onDrawBehind {
            val opening = unfold()
            scale(unit, unit, Offset.Zero) {
                translate(2f * opening, 1.5f * opening) {
                    drawPath(Return, reverse)
                    drawPath(Return, foldShade)
                    clipPath(Return) { drawPath(Pile[1], Color.White.copy(alpha = .14f), style = pileStroke) }
                }
                translate(0f, -3f * opening) {
                    translate(0f, 2f) { drawPath(Fold, Color(0xFFC04666)) }
                    drawPath(Fold, nap)
                    drawPath(Fold, topLight)
                    clipPath(Fold) {
                        drawPath(Pile[0], Color.White.copy(alpha = .21f), style = pileStroke)
                        drawPath(Pile[1], Color(0xFF932744).copy(alpha = .18f), style = pileStroke)
                    }
                    drawPath(Selvage, Color(0xFFFFDBB8).copy(alpha = .65f), style = seam)
                    val look = if (layoutDirection == LayoutDirection.Ltr) -2.4f * opening else 2.4f * opening
                    for (eye in 0..1) {
                        val top = Offset(34f + eye * 15.5f + look, 43f - eye * 4f + opening * 1.2f)
                        drawRoundRect(Color(0xFF40243F), top, Size(6.4f, 11.5f), CornerRadius(3.2f))
                        drawCircle(Color(0xFFFFC9BD), 1.0f, top + Offset(2.2f, 2.3f))
                    }
                }
            }
        }
    })
}
