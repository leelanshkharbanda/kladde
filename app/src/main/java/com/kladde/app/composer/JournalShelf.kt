package com.kladde.app.composer

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.matteGlass
import com.kladde.app.feed.FrostedTimeline
import com.kladde.app.feed.LocalFeedLayer

internal val journalShelfVerticalInset = 12.dp

private val ShelfOuterShape = RoundedCornerShape(KladdeSpacing.composerCorner)

internal fun Modifier.journalShelfInset() =
    widthIn(max = KladdeSpacing.maxContentWidth)
        .fillMaxWidth()
        .padding(horizontal = KladdeSpacing.composerInset, vertical = journalShelfVerticalInset)

@Composable
internal fun JournalShelf(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    focusedGlow: Float = 0f,
    focusedGlowProvider: (() -> Float)? = null,
    mood: Int? = null,
    quiet: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = KladdeTheme.colors
    val timeline = LocalFeedLayer.current.takeUnless { KladdeTheme.preferSolidPanels }
    val springSize =
        if (!animate || KladdeTheme.reducedMotion) {
            Modifier
        } else {
            Modifier.animateContentSize(
                animationSpec = spring(dampingRatio = 1f, stiffness = 360f),
                alignment = Alignment.BottomCenter,
            )
        }
    if (quiet) {
        val corner = 20.dp
        Surface(
            modifier =
                Modifier
                    .drawBehind {
                        val cover = (journalShelfVerticalInset + corner).toPx().coerceAtMost(size.height)
                        drawRect(colors.canvas, Offset(0f, size.height - cover), Size(size.width, cover))
                    }.then(modifier),
            shape = RoundedCornerShape(corner),
            color = colors.raisedPanel,
            contentColor = colors.mainText,
            border = BorderStroke(1.dp, colors.controlOutline),
        ) {
            Box(springSize) { content() }
        }
        return
    }
    val glowOverlay =
        if (focusedGlowProvider != null) {
            val accent = colors.accent
            Modifier.drawWithCache {
                val outline = ShelfOuterShape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = 1.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    val alpha = focusedGlowProvider().coerceIn(0f, 1f)
                    if (alpha > 0.01f) {
                        drawOutline(outline, color = accent, alpha = alpha, style = stroke)
                    }
                }
            }
        } else {
            Modifier
        }
    Surface(
        modifier =
            Modifier
                .drawWithCache {
                    val edge = (journalShelfVerticalInset.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(.5f)
                    val fade =
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f - edge * 1.6f to Color.Transparent,
                            1f - edge to colors.canvas,
                        )
                    onDrawBehind { drawRect(fade) }
                }.then(modifier)
                .dropShadow(
                    shape = ShelfOuterShape,
                    shadow = Shadow(radius = 14.dp, color = colors.ambientShadow),
                ),
        shape = ShelfOuterShape,
        color = Color.Transparent,
        contentColor = colors.mainText,
        border = null,
    ) {
        Box {
            if (timeline != null) FrostedTimeline(timeline, colors.canvas, Modifier.matchParentSize())
            Box(
                Modifier
                    .matteGlass(
                        shape = ShelfOuterShape,
                        accentGlow = if (focusedGlowProvider != null) 0f else focusedGlow,
                        elevated = true,
                        frosted = timeline != null,
                        reflectedMood = mood,
                    ).then(glowOverlay)
                    .then(springSize),
            ) { content() }
        }
    }
}

@Composable
internal fun JournalWritePrompt(
    label: String,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            BasicText(label, style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.secondaryText))
        }
        trailing?.invoke()
    }
}
