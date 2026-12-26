package com.kladde.app.design

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import android.graphics.Canvas as AndroidCanvas

private const val GRAIN_TILE_PX = 128

internal val DarkFrostedGlassFill = Color(0xF0121216)
internal val LightFrostedGlassFill = Color(0xE8FFFFFF)

private object TactileShaderCache {
    private val grainBrushes = ConcurrentHashMap<Boolean, ShaderBrush>(2)
    private val dotGridBrushes = ConcurrentHashMap<Int, ShaderBrush>(8)

    fun grainBrush(isDark: Boolean): ShaderBrush =
        grainBrushes.getOrPut(isDark) {
            val grainStrength = if (isDark) .028f else .020f
            val pixels = IntArray(GRAIN_TILE_PX * GRAIN_TILE_PX)
            for (y in 0 until GRAIN_TILE_PX) {
                for (x in 0 until GRAIN_TILE_PX) {
                    val n = paperHash(x.toFloat(), y.toFloat()) - 0.5f
                    val alpha = (abs(n) * grainStrength).coerceIn(0f, 0.08f)
                    val tone =
                        if (n >= 0f) {
                            1f
                        } else if (isDark) {
                            0f
                        } else {
                            0.15f
                        }
                    val a = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val c = (tone * 255f + 0.5f).toInt().coerceIn(0, 255)
                    pixels[y * GRAIN_TILE_PX + x] = (a shl 24) or (c shl 16) or (c shl 8) or c
                }
            }
            val bitmap = Bitmap.createBitmap(pixels, GRAIN_TILE_PX, GRAIN_TILE_PX, Bitmap.Config.ARGB_8888)
            ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
        }

    fun dotGridBrush(
        stepPx: Int,
        radiusPx: Float,
        color: Color,
    ): ShaderBrush {
        val key = (stepPx * 31 + (radiusPx * 100f).toInt()) * 31 + color.toArgb()
        return dotGridBrushes.getOrPut(key) {
            if (dotGridBrushes.size >= 16) dotGridBrushes.clear()
            val bitmap = Bitmap.createBitmap(stepPx, stepPx, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() }
            AndroidCanvas(bitmap).drawCircle(stepPx * 0.5f, stepPx * 0.5f, radiusPx, paint)
            ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
        }
    }

    private fun paperHash(
        px: Float,
        py: Float,
    ): Float {
        var p3x = fract(px * 0.1031f)
        var p3y = fract(py * 0.1031f)
        var p3z = fract(px * 0.1031f)
        val dot = p3x * (p3y + 33.33f) + p3y * (p3z + 33.33f) + p3z * (p3x + 33.33f)
        p3x += dot
        p3y += dot
        p3z += dot
        return fract((p3x + p3y) * p3z)
    }

    private fun fract(value: Float): Float = value - floor(value)
}

/**
 * Renders Kladde's tactile stationery surface: crisp paper/ink fill, ultra-fine micro-grain,
 * and a disciplined 1 dp outline. Only [frosted] surfaces (such as the floating composer dock
 * over scrolling entries) use translucent vellum. Respects [KladdeTheme.preferSolidPanels].
 */
internal fun Modifier.matteGlass(
    shape: Shape = RoundedCornerShape(KladdeSpacing.composerCorner),
    accentGlow: Float = 0f,
    pressHighlight: Float = 0f,
    elevated: Boolean = false,
    frosted: Boolean = false,
    reflectedMood: Int? = null,
): Modifier =
    composed {
        val colors = KladdeTheme.colors
        val solid = KladdeTheme.preferSolidPanels
        val grainBrush =
            remember(solid, colors.isDark) {
                if (solid) null else TactileShaderCache.grainBrush(colors.isDark)
            }
        drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val baseColor =
                when {
                    solid -> colors.raisedPanel
                    frosted && colors.isDark -> DarkFrostedGlassFill
                    frosted -> LightFrostedGlassFill
                    colors.isDark -> if (elevated) Color(0xFF151519) else colors.raisedPanel
                    else -> colors.raisedPanel
                }
            val rimStroke = Stroke(width = 1.dp.toPx())
            val accentAlpha = accentGlow.coerceIn(0f, 1f)
            val pressAlpha = pressHighlight.coerceIn(0f, 1f)
            // Restrained thermal mood wash, only when a mood is explicitly reflected on a frosted shelf.
            val reflection =
                if (!solid && frosted && reflectedMood != null) {
                    val tint = colors.moodFill(reflectedMood)
                    Brush.radialGradient(
                        listOf(
                            tint.copy(alpha = if (colors.isDark) .22f else .18f),
                            tint.copy(alpha = 0f),
                        ),
                        center = Offset(size.width * .18f, size.height * .90f),
                        radius = size.width * .56f,
                    )
                } else {
                    null
                }
            val borderColor =
                if (pressAlpha > 0.01f) {
                    lerp(colors.controlOutline, colors.mainText, 0.20f * pressAlpha)
                } else {
                    colors.controlOutline
                }
            val pressOverlayColor =
                if (colors.isDark) {
                    Color.White.copy(alpha = 0.06f * pressAlpha)
                } else {
                    Color.Black.copy(alpha = 0.04f * pressAlpha)
                }
            onDrawBehind {
                drawOutline(outline, color = baseColor)
                if (reflection != null) drawOutline(outline, brush = reflection)
                if (grainBrush != null) drawOutline(outline, brush = grainBrush)
                if (pressAlpha > 0.01f) drawOutline(outline, color = pressOverlayColor)
                drawOutline(outline, color = borderColor, style = rimStroke)
                if (accentAlpha > 0.01f) {
                    drawOutline(outline, color = colors.accent, alpha = accentAlpha, style = rimStroke)
                }
            }
        }
    }

/**
 * Kladde's signature architectural dot-grid daybook canvas.
 * Renders a calm, fine dot grid across journal pages — warm graphite ink on archival paper
 * in light mode, subtle dot matrix on true OLED black in dark mode.
 * Collapses cleanly to solid canvas when [KladdeTheme.preferSolidPanels] is enabled.
 */
internal fun Modifier.notebookDotGrid(
    spacing: Dp = 18.dp,
    dotRadius: Dp = 0.95.dp,
): Modifier =
    composed {
        val colors = KladdeTheme.colors
        if (KladdeTheme.preferSolidPanels) return@composed this
        val dotColor =
            if (colors.isDark) {
                Color.White.copy(alpha = 0.085f)
            } else {
                Color(0xFF18181B).copy(alpha = 0.085f)
            }
        drawWithCache {
            val step = spacing.toPx().coerceAtLeast(12f).toInt()
            val radius = dotRadius.toPx().coerceAtLeast(0.8f)
            val tileBrush = TactileShaderCache.dotGridBrush(step, radius, dotColor)
            onDrawBehind {
                drawRect(brush = tileBrush)
            }
        }
    }
