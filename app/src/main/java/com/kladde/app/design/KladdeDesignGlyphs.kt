package com.kladde.app.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal enum class DesignIcon {
    Add,
    ArrowDown,
    ArrowLeft,
    ArrowRight,
    ArrowUp,
    Back,
    Bookmark,
    BookmarkFilled,
    Calendar,
    Chevron,
    Close,
    Copy,
    Edit,
    Grid,
    List,
    Minus,
    Mood,
    Profile,
    Reset,
    Save,
    Search,
    Sliders,
    Tag,
    Trash,
    Voice,
    Play,
    Pause,
}

private object GlyphPaths {
    val stroke = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val arrowUp =
        Path().apply {
            moveTo(6.5f, 11f)
            lineTo(12f, 5.5f)
            lineTo(17.5f, 11f)
        }
    val arrowDown =
        Path().apply {
            moveTo(6.5f, 13f)
            lineTo(12f, 18.5f)
            lineTo(17.5f, 13f)
        }
    val arrowLeft =
        Path().apply {
            moveTo(11f, 6.5f)
            lineTo(5.5f, 12f)
            lineTo(11f, 17.5f)
        }
    val arrowRight =
        Path().apply {
            moveTo(13f, 6.5f)
            lineTo(18.5f, 12f)
            lineTo(13f, 17.5f)
        }
    val chevronLtr =
        Path().apply {
            moveTo(9f, 5f)
            lineTo(15f, 12f)
            lineTo(9f, 19f)
        }
    val chevronRtl =
        Path().apply {
            moveTo(15f, 5f)
            lineTo(9f, 12f)
            lineTo(15f, 19f)
        }
    val backLtr =
        Path().apply {
            moveTo(11f, 6f)
            lineTo(5f, 12f)
            lineTo(11f, 18f)
        }
    val backRtl =
        Path().apply {
            moveTo(13f, 6f)
            lineTo(19f, 12f)
            lineTo(13f, 18f)
        }
    val bookmark =
        Path().apply {
            moveTo(6.5f, 4f)
            lineTo(17.5f, 4f)
            lineTo(17.5f, 20f)
            lineTo(12f, 16.2f)
            lineTo(6.5f, 20f)
            close()
        }
    val editPencil =
        Path().apply {
            moveTo(4.5f, 19.5f)
            lineTo(6f, 14.5f)
            lineTo(16.2f, 4.3f)
            lineTo(19.7f, 7.8f)
            lineTo(9.5f, 18f)
            close()
        }
    val resetArrow =
        Path().apply {
            moveTo(4.5f, 4.5f)
            lineTo(4.5f, 9.5f)
            lineTo(9.5f, 9.5f)
        }
    val saveArrow =
        Path().apply {
            moveTo(6f, 11f)
            lineTo(12f, 5f)
            lineTo(18f, 11f)
        }
    val tagOutline =
        Path().apply {
            moveTo(3f, 13f)
            lineTo(12f, 4f)
            lineTo(20f, 4f)
            lineTo(20f, 12f)
            lineTo(11f, 21f)
            close()
        }
}

@Composable
internal fun DesignGlyph(
    icon: DesignIcon,
    size: Dp = 20.dp,
    color: Color = KladdeTheme.colors.mainText,
) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, this.size.height / 24f, pivot = Offset.Zero) {
            val stroke = GlyphPaths.stroke

            fun line(
                x1: Float,
                y1: Float,
                x2: Float,
                y2: Float,
            ) {
                drawLine(color, Offset(x1, y1), Offset(x2, y2), stroke.width, StrokeCap.Round)
            }
            when (icon) {
                DesignIcon.Add -> {
                    line(12f, 4f, 12f, 20f)
                    line(4f, 12f, 20f, 12f)
                }

                DesignIcon.ArrowDown -> {
                    line(12f, 5.5f, 12f, 18.5f)
                    drawPath(GlyphPaths.arrowDown, color, style = stroke)
                }

                DesignIcon.ArrowLeft -> {
                    line(5.5f, 12f, 18.5f, 12f)
                    drawPath(GlyphPaths.arrowLeft, color, style = stroke)
                }

                DesignIcon.ArrowRight -> {
                    line(5.5f, 12f, 18.5f, 12f)
                    drawPath(GlyphPaths.arrowRight, color, style = stroke)
                }

                DesignIcon.ArrowUp -> {
                    line(12f, 5.5f, 12f, 18.5f)
                    drawPath(GlyphPaths.arrowUp, color, style = stroke)
                }

                DesignIcon.Back -> {
                    line(5.5f, 12f, 19f, 12f)
                    drawPath(
                        if (layoutDirection == LayoutDirection.Ltr) GlyphPaths.backLtr else GlyphPaths.backRtl,
                        color,
                        style = stroke,
                    )
                }

                DesignIcon.Bookmark -> {
                    drawPath(GlyphPaths.bookmark, color, style = stroke)
                }

                DesignIcon.BookmarkFilled -> {
                    drawPath(GlyphPaths.bookmark, color)
                }

                DesignIcon.Calendar -> {
                    drawRoundRect(color, Offset(3f, 4f), Size(18f, 17f), CornerRadius(3f), style = stroke)
                    line(3f, 9f, 21f, 9f)
                    for (y in 13..17 step 4) {
                        for (x in 7..17 step 5) drawCircle(color, 0.9f, Offset(x.toFloat(), y.toFloat()))
                    }
                }

                DesignIcon.Chevron -> {
                    drawPath(
                        if (layoutDirection == LayoutDirection.Ltr) GlyphPaths.chevronLtr else GlyphPaths.chevronRtl,
                        color,
                        style = stroke,
                    )
                }

                DesignIcon.Close -> {
                    line(5f, 5f, 19f, 19f)
                    line(19f, 5f, 5f, 19f)
                }

                DesignIcon.Copy -> {
                    drawRoundRect(color, Offset(8f, 8f), Size(12f, 12f), CornerRadius(2.5f), style = stroke)
                    line(5f, 15f, 4f, 15f)
                    line(4f, 15f, 4f, 5.5f)
                    line(4f, 5.5f, 15f, 5.5f)
                }

                DesignIcon.Edit -> {
                    drawPath(GlyphPaths.editPencil, color, style = stroke)
                    line(14f, 6.5f, 17.5f, 10f)
                }

                DesignIcon.Grid -> {
                    drawRoundRect(color, Offset(4f, 4f), Size(6.5f, 6.5f), CornerRadius(1.8f), style = stroke)
                    drawRoundRect(color, Offset(13.5f, 4f), Size(6.5f, 6.5f), CornerRadius(1.8f), style = stroke)
                    drawRoundRect(color, Offset(4f, 13.5f), Size(6.5f, 6.5f), CornerRadius(1.8f), style = stroke)
                    drawRoundRect(color, Offset(13.5f, 13.5f), Size(6.5f, 6.5f), CornerRadius(1.8f), style = stroke)
                }

                DesignIcon.List -> {
                    line(8f, 6.5f, 20f, 6.5f)
                    line(8f, 12f, 20f, 12f)
                    line(8f, 17.5f, 20f, 17.5f)
                    drawCircle(color, 1.15f, Offset(4.5f, 6.5f))
                    drawCircle(color, 1.15f, Offset(4.5f, 12f))
                    drawCircle(color, 1.15f, Offset(4.5f, 17.5f))
                }

                DesignIcon.Minus -> {
                    line(4f, 12f, 20f, 12f)
                }

                DesignIcon.Mood -> {
                    drawCircle(color, 9f, Offset(12f, 12f), style = stroke)
                    drawCircle(color, 1.1f, Offset(9f, 10f))
                    drawCircle(color, 1.1f, Offset(15f, 10f))
                    drawArc(color, 20f, 140f, false, Offset(8f, 10f), Size(8f, 6f), style = stroke)
                }

                DesignIcon.Profile -> {
                    drawCircle(color, 4f, Offset(12f, 7f))
                    drawArc(color, 180f, 180f, true, Offset(4f, 13f), Size(16f, 14f))
                }

                DesignIcon.Reset -> {
                    drawArc(color, -145f, 290f, false, Offset(4.5f, 4.5f), Size(15f, 15f), style = stroke)
                    drawPath(GlyphPaths.resetArrow, color, style = stroke)
                }

                DesignIcon.Save -> {
                    line(12f, 5f, 12f, 20f)
                    drawPath(GlyphPaths.saveArrow, color, style = stroke)
                }

                DesignIcon.Search -> {
                    drawCircle(color, 6.5f, Offset(10.5f, 10.5f), style = stroke)
                    line(15.5f, 15.5f, 21f, 21f)
                }

                DesignIcon.Sliders -> {
                    line(3f, 7f, 6f, 7f)
                    drawCircle(color, 2.5f, Offset(9f, 7f), style = stroke)
                    line(12f, 7f, 21f, 7f)
                    line(3f, 17f, 12f, 17f)
                    drawCircle(color, 2.5f, Offset(15f, 17f), style = stroke)
                    line(18f, 17f, 21f, 17f)
                }

                DesignIcon.Tag -> {
                    drawPath(GlyphPaths.tagOutline, color, style = stroke)
                    drawCircle(color, 1.2f, Offset(16.5f, 7.5f))
                }

                DesignIcon.Trash -> {
                    line(4.5f, 7f, 19.5f, 7f)
                    line(9.5f, 4f, 14.5f, 4f)
                    drawRoundRect(color, Offset(6.5f, 7f), Size(11f, 13f), CornerRadius(2f), style = stroke)
                    line(10f, 11f, 10f, 16.5f)
                    line(14f, 11f, 14f, 16.5f)
                }

                DesignIcon.Play -> {
                    val triangle =
                        Path().apply {
                            moveTo(8f, 4f)
                            lineTo(20f, 12f)
                            lineTo(8f, 20f)
                            close()
                        }
                    drawPath(triangle, color)
                }

                DesignIcon.Pause -> {
                    drawRoundRect(color, Offset(6f, 4f), Size(4.5f, 16f), CornerRadius(1.5f))
                    drawRoundRect(color, Offset(13.5f, 4f), Size(4.5f, 16f), CornerRadius(1.5f))
                }

                DesignIcon.Voice -> {
                    drawRoundRect(color, Offset(9f, 2f), Size(6f, 12f), CornerRadius(3f), style = stroke)
                    drawArc(color, 0f, 180f, false, Offset(5f, 6f), Size(14f, 12f), style = stroke)
                    line(12f, 18f, 12f, 22f)
                    line(8f, 22f, 16f, 22f)
                }
            }
        }
    }
}
