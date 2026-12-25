package com.kladde.app.feed

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kladde.app.composer.journalShelfVerticalInset
import kotlin.math.ceil

// The feed owns the display list. The sibling dock can replay it without capturing text,
// keyboard, dialogs or other windows. Never retain the layer across route disposal.
internal val LocalFeedLayer = staticCompositionLocalOf<GraphicsLayer?> { null }

internal fun Modifier.recordTimeline(layer: GraphicsLayer?): Modifier {
    if (layer == null) return this
    return drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

@Composable
internal fun FrostedTimeline(
    layer: GraphicsLayer,
    canvas: Color,
    modifier: Modifier,
) {
    // Sample a padded quarter-resolution slice. Overscan keeps glyphs at the boundary
    // from smearing along the rim. The editable foreground never enters this layer.
    // Reuse a single GraphicsLayer and BlurEffect per density so 120 Hz dock height
    // changes (IME scrub, scroll collapse, multiline typing) never reallocate GPU nodes.
    val density = LocalDensity.current
    val currentCanvas by rememberUpdatedState(canvas)
    val currentLayer by rememberUpdatedState(layer)
    val factor = 4f
    val padPx = remember(density) { with(density) { 20.dp.toPx() } }
    val insetPx = remember(density) { with(density) { journalShelfVerticalInset.toPx() } }
    val blurEffect =
        remember(density) {
            val radius = with(density) { 14.dp.toPx() } / factor
            BlurEffect(radius, radius, TileMode.Clamp)
        }
    val frost = rememberGraphicsLayer()
    Spacer(
        modifier.drawBehind {
            if (size.width <= 0f || size.height <= 0f) return@drawBehind
            if (frost.renderEffect !== blurEffect) {
                frost.renderEffect = blurEffect
                frost.clip = true
            }
            val source = currentLayer
            val bg = currentCanvas
            if (source.size.width <= 0 || source.size.height <= 0) {
                drawRect(bg)
                return@drawBehind
            }
            val sample =
                IntSize(
                    ceil((size.width + 2f * padPx) / factor).toInt().coerceAtLeast(1),
                    ceil((size.height + 2f * padPx) / factor).toInt().coerceAtLeast(1),
                )
            val width = size.width
            val bottom = size.height + insetPx
            frost.record(size = sample) {
                drawRect(bg)
                scale(1f / factor, pivot = Offset.Zero) {
                    translate(
                        left = padPx + (width - source.size.width) / 2f,
                        top = padPx + bottom - source.size.height,
                    ) { drawLayer(source) }
                }
            }
            translate(-padPx, -padPx) {
                scale(factor, pivot = Offset.Zero) { drawLayer(frost) }
            }
        },
    )
}
