package com.kladde.app.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import java.util.Locale

internal fun resolveKladdeTextColor(
    explicit: Color,
    styleColor: Color,
    localContentColor: Color,
): Color = explicit.takeOrElse { styleColor.takeOrElse { localContentColor } }

@Composable
fun KladdeText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = KladdeTheme.typography.body,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
) {
    val textColor = resolveKladdeTextColor(color, style.color, LocalContentColor.current)
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = textColor),
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
    )
}

@Composable
fun KladdeScreenSurface(
    modifier: Modifier = Modifier,
    color: Color = KladdeTheme.colors.canvas,
    contentColor: Color = KladdeTheme.colors.mainText,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = color,
        contentColor = contentColor,
        content = content,
    )
}

@Composable
fun FloatingPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(KladdeSpacing.composerCorner),
    elevation: Dp = 6.dp,
    borderColor: Color = KladdeTheme.colors.hairline,
    accentGlow: Float = 0f,
    pressHighlight: Float = 0f,
    elevated: Boolean = false,
    reflectedMood: Int? = null,
    content: @Composable () -> Unit,
) {
    val colors = KladdeTheme.colors
    val focusAccent = if (borderColor == colors.accent) 1f else accentGlow
    Surface(
        modifier =
            modifier
                .shadow(if (colors.isDark) 0.dp else elevation, shape, false, colors.ambientShadow, colors.ambientShadow)
                .matteGlass(
                    shape = shape,
                    accentGlow = focusAccent,
                    pressHighlight = pressHighlight,
                    elevated = elevated,
                    reflectedMood = reflectedMood,
                ),
        shape = shape,
        color = Color.Transparent,
        contentColor = colors.mainText,
        border = null,
        content = content,
    )
}

@Composable
fun FloatingIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = KladdeSpacing.minTouchTarget,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val pressHighlight by animateFloatAsState(
        if (pressed && !KladdeTheme.reducedMotion) 1f else 0f,
        PressHighlightSpring,
        label = "FloatingIconPress",
    )
    FloatingPanel(
        modifier =
            modifier
                .pressScale(source, tick = true)
                .size(size.coerceAtLeast(KladdeSpacing.minTouchTarget))
                .kladdeFocusRing(CircleShape)
                .clip(CircleShape)
                .clickable(enabled = enabled, interactionSource = source, role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
        shape = CircleShape,
        elevation = 4.dp,
        pressHighlight = pressHighlight,
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
fun AvatarBadge(
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = KladdeSpacing.feedAvatar,
    backgroundColor: Color = KladdeTheme.colors.chipBackground,
    textColor: Color = KladdeTheme.colors.mainText,
    borderColor: Color? = null,
    portrait: Painter? = null,
) {
    val shape = CircleShape
    val type = if (size >= KladdeSpacing.heroAvatar) KladdeTheme.typography.hero else KladdeTheme.typography.chip
    Box(
        modifier =
            modifier
                .size(size)
                .clip(shape)
                .background(backgroundColor)
                .then(
                    if (borderColor != null) Modifier.border(2.dp, borderColor, shape) else Modifier,
                ),
        contentAlignment = Alignment.Center,
    ) {
        if (portrait != null) {
            Image(
                painter = portrait,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
            val initial = remember(label, locale) { avatarInitial(label, locale) }
            BasicText(
                text = initial,
                style =
                    type.copy(
                        color = textColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                maxLines = 1,
            )
        }
    }
}

/**
 * Overlapping portrait stack (up to 3 avatars) used in the Home Day summary pill
 * and Day Overview hero edge.
 */
@Composable
fun StackedAvatars(
    labels: List<String>,
    modifier: Modifier = Modifier,
    avatarSize: Dp = 22.dp,
    overlap: Dp = 7.dp,
    portraits: List<Painter?> = emptyList(),
) {
    val colors = KladdeTheme.colors
    val palette =
        listOf(
            Color(0xFFE3DBFF) to Color(0xFF45315F),
            Color(0xFFFFDBBD) to Color(0xFF633328),
            Color(0xFFBDE9DD) to Color(0xFF19453A),
        )
    val count = portraitStackCount(labels, portraits)
    if (count == 0) return
    val step = avatarSize - overlap
    val totalWidth = stackedWidth(count, avatarSize, overlap)
    Box(modifier = modifier.width(totalWidth).height(avatarSize)) {
        repeat(count) { index ->
            val (bg, fg) = palette[index % palette.size]
            AvatarBadge(
                label = labels.getOrNull(index).orEmpty(),
                portrait = portraits.getOrNull(index),
                size = avatarSize,
                backgroundColor = bg,
                textColor = fg,
                borderColor = colors.canvas,
                modifier = Modifier.offset(x = step * index),
            )
        }
    }
}

private fun portraitStackCount(
    labels: List<String>,
    portraits: List<Painter?>,
): Int = maxOf(labels.size, portraits.indexOfLast { it != null } + 1).coerceAtMost(3)

@Composable
fun MetadataPill(
    label: String,
    modifier: Modifier = Modifier,
    backgroundColor: Color = KladdeTheme.colors.chipBackground,
    contentColor: Color = KladdeTheme.colors.mainText,
    borderTint: Color? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val action =
        if (onClick != null) {
            val source = remember { MutableInteractionSource() }
            Modifier
                .pressScale(source)
                .sizeIn(
                    minWidth = KladdeSpacing.minTouchTarget,
                    minHeight = KladdeSpacing.minTouchTarget,
                ).kladdeFocusRing(CircleShape)
                .clip(CircleShape)
                .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
        } else {
            Modifier
        }
    Box(modifier = modifier.then(action), contentAlignment = Alignment.Center) {
        val colors = KladdeTheme.colors
        val useGlassBorder = !KladdeTheme.preferSolidPanels && (borderTint != null || backgroundColor == colors.chipBackground)
        Row(
            modifier =
                Modifier
                    .background(backgroundColor, CircleShape)
                    .then(
                        if (useGlassBorder) {
                            Modifier.border(
                                0.85.dp,
                                borderTint ?: if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.09f),
                                CircleShape,
                            )
                        } else {
                            Modifier
                        },
                    ).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leading != null) leading()
            BasicText(
                text = label,
                style = KladdeTheme.typography.chip.copy(color = contentColor),
            )
        }
    }
}

@Composable
fun CompactCountBadge(
    label: String,
    backgroundColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .background(backgroundColor, CircleShape)
                .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = KladdeTheme.typography.monoMeta.copy(color = contentColor),
            maxLines = 1,
        )
    }
}

private data class CountBadge(
    val label: String,
    val background: Color,
    val foreground: Color,
)

private fun stackedWidth(
    count: Int,
    size: Dp = 22.dp,
    overlap: Dp = 7.dp,
): Dp = size + (size - overlap) * (count - 1)

@Composable
fun DaySummaryPill(
    dayLabel: String,
    entryCount: Int,
    modifier: Modifier = Modifier,
    stepsLabel: String? = null,
    photoCount: Int = 0,
    eventCount: Int = 0,
    workoutCount: Int = 0,
    peopleLabels: List<String> = emptyList(),
    peoplePortraits: List<Painter?> = emptyList(),
    accessibleSummary: String = dayLabel,
    isHeading: Boolean = false,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    accentGlow: Float = 0f,
    chevronRotation: Float = 0f,
    mood: Int? = null,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val title = KladdeTheme.typography.rowTitle.copy(color = colors.mainText)
    val countStyle = KladdeTheme.typography.monoMeta
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val peopleCount = portraitStackCount(peopleLabels, peoplePortraits)
    val counts =
        listOfNotNull(
            stepsLabel?.let { CountBadge(it, colors.pillStepsBg, colors.pillStepsFg) },
            entryCount.takeIf { it > 0 }?.let { CountBadge(it.toString(), colors.pillEntriesBg, colors.pillEntriesFg) },
            photoCount.takeIf { it > 0 }?.let { CountBadge(it.toString(), colors.pillPhotosBg, colors.pillPhotosFg) },
            eventCount.takeIf { it > 0 }?.let { CountBadge(it.toString(), colors.pillEventsBg, colors.pillEventsFg) },
            workoutCount.takeIf { it > 0 }?.let { CountBadge(it.toString(), colors.pillWorkoutBg, colors.pillWorkoutFg) },
        )
    val gap = 6.dp
    val edge = 12.dp
    val calendarSize = 18.dp
    val chevronSize = 12.dp
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val pressHighlight by animateFloatAsState(
        if (pressed && !KladdeTheme.reducedMotion) 1f else 0f,
        PressHighlightSpring,
        label = "DayPillPress",
    )
    BoxWithConstraints(modifier) {
        fun widthOf(
            label: String,
            style: TextStyle,
        ) = with(density) {
            measurer
                .measure(label, style, softWrap = false)
                .size.width
                .toDp()
        }

        val portraitWidth = if (peopleCount == 0) 0.dp else stackedWidth(peopleCount) + gap
        val reserved = edge * 2 + calendarSize + chevronSize + gap * 2 + portraitWidth
        var remaining = maxWidth - reserved - widthOf(dayLabel, title)
        val visibleCounts =
            counts.takeWhile { badge ->
                remaining -= widthOf(badge.label, countStyle) + 14.dp + gap
                remaining >= 0.dp
            }
        FloatingPanel(
            modifier =
                Modifier
                    .pressScale(source)
                    .sizeIn(
                        minWidth = KladdeSpacing.minTouchTarget,
                        minHeight = KladdeSpacing.minTouchTarget,
                    ).kladdeFocusRing(CircleShape)
                    .clip(CircleShape)
                    .combinedClickable(
                        interactionSource = source,
                        role = Role.Button,
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onLongClickLabel = onLongClickLabel,
                    ).clearAndSetSemantics {
                        contentDescription = accessibleSummary
                        if (isHeading) heading()
                    },
            shape = CircleShape,
            elevation = 3.dp,
            accentGlow = accentGlow,
            pressHighlight = pressHighlight,
            elevated = false,
            reflectedMood = null,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = edge, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (mood == null) {
                    DesignGlyph(DesignIcon.Calendar, calendarSize, colors.mainText)
                } else {
                    MoodFaceReactive(mood, size = calendarSize, announce = false)
                }
                BasicText(dayLabel, Modifier.weight(1f, fill = false), title)
                visibleCounts.forEach { badge ->
                    CompactCountBadge(badge.label, badge.background, badge.foreground)
                }
                if (peopleCount > 0) {
                    StackedAvatars(labels = peopleLabels, portraits = peoplePortraits)
                }
                Box(Modifier.graphicsLayer { rotationZ = chevronRotation }) {
                    DesignGlyph(DesignIcon.Chevron, chevronSize, colors.secondaryText)
                }
            }
        }
    }
}

@Composable
fun SheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    closeAtEnd: Boolean = false,
    closeLabel: String = stringResource(R.string.action_close),
) {
    val colors = KladdeTheme.colors
    val close: @Composable () -> Unit = {
        FloatingIconButton(
            onClick = onClose,
            contentDescription = closeLabel,
        ) {
            DesignGlyph(DesignIcon.Close)
        }
    }
    val label: @Composable (Modifier) -> Unit = {
        BasicText(
            text = title,
            modifier = it.semantics { heading() },
            style =
                KladdeTheme.typography.section.copy(
                    color = colors.mainText,
                    textAlign = TextAlign.Center,
                ),
        )
    }
    val header =
        modifier
            .fillMaxWidth()
            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp)
    if (trailing == null) {
        Box(header.sizeIn(minHeight = KladdeSpacing.minTouchTarget)) {
            label(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center)
                    .padding(horizontal = KladdeSpacing.minTouchTarget + KladdeSpacing.control),
            )
            Box(Modifier.align(if (closeAtEnd) Alignment.CenterEnd else Alignment.CenterStart)) {
                close()
            }
        }
    } else {
        Row(
            modifier = header,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.control),
        ) {
            close()
            label(Modifier.weight(1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.control),
                content = trailing,
            )
        }
    }
}

@Composable
fun KladdeEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = KladdeTheme.colors
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KladdeMark(size = 48.dp)
        BasicText(
            text = title,
            style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
        )
        BasicText(
            text = body,
            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(4.dp))
            MetadataPill(
                label = actionLabel,
                backgroundColor = colors.accent,
                contentColor = colors.canvas,
                onClick = onAction,
                modifier = Modifier.sizeIn(minHeight = KladdeSpacing.minTouchTarget),
            )
        }
    }
}

@Composable
fun KladdeHairline(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(KladdeTheme.colors.hairline),
    )
}

@Composable
fun KladdePrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val colors = KladdeTheme.colors
    val bg =
        when {
            !enabled -> colors.chipBackground
            destructive -> colors.destructive
            else -> colors.accent
        }
    val fg =
        when {
            !enabled -> colors.secondaryText
            else -> colors.canvas
        }
    val source = remember { MutableInteractionSource() }
    Box(
        modifier =
            modifier
                .pressScale(source, tick = true)
                .sizeIn(minHeight = KladdeSpacing.minTouchTarget)
                .kladdeFocusRing(CircleShape, innerSeparator = true)
                .clip(CircleShape)
                .background(bg)
                .clickable(interactionSource = source, enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = KladdeTheme.typography.rowTitle.copy(color = fg),
        )
    }
}

@Composable
fun KladdeSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = KladdeTheme.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val pressHighlight by animateFloatAsState(
        if (pressed && !KladdeTheme.reducedMotion) 1f else 0f,
        PressHighlightSpring,
        label = "SecondaryPress",
    )
    Box(
        modifier =
            modifier
                .pressScale(source, tick = true)
                .sizeIn(minHeight = KladdeSpacing.minTouchTarget)
                .kladdeFocusRing(CircleShape)
                .clip(CircleShape)
                .matteGlass(shape = CircleShape, pressHighlight = pressHighlight)
                .clickable(interactionSource = source, enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style =
                KladdeTheme.typography.rowTitle.copy(
                    color = if (enabled) colors.mainText else colors.secondaryText,
                ),
        )
    }
}

@Composable
fun KladdeIconGlyph(
    icon: ImageVector,
    contentDescription: String?,
    tint: Color = KladdeTheme.colors.mainText,
    size: Dp = 20.dp,
) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = tint,
        modifier = Modifier.size(size),
    )
}

private val PressHighlightSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 720f)
private val PressDownSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 780f, visibilityThreshold = 0.001f)
private val PressReleaseSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 680f, visibilityThreshold = 0.001f)
private val PressCancelSpring = spring<Float>(dampingRatio = 0.92f, stiffness = 720f, visibilityThreshold = 0.001f)
private val SheetBackdropSpring =
    spring<Float>(
        dampingRatio = 0.90f,
        stiffness = 440f,
        visibilityThreshold = 0.0005f,
    )
private const val QUICK_TAP_VELOCITY = 16f

/**
 * Draws a crisp 2 dp [KladdeTheme.colors.accent] perimeter focus ring matched to [shape]
 * immediately on keyboard, D-pad, or Switch Access focus. Must be placed before the focusable
 * interaction modifier (`clickable`, `selectable`, `toggleable`) so [onFocusChanged] observes it.
 *
 * When [innerSeparator] is true (for solid accent or destructive fills such as
 * [KladdePrimaryButton]), also draws a 1 dp [KladdeTheme.colors.canvas] separator directly inside
 * the 2 dp outer ring so the focus indicator keeps at least 3.0:1 contrast against both the canvas
 * and the button fill.
 */
@Composable
fun Modifier.kladdeFocusRing(
    shape: Shape,
    innerSeparator: Boolean = false,
): Modifier {
    val colors = KladdeTheme.colors
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (!focused) return@drawWithContent
            val outerStrokePx = 2.dp.toPx()
            if (innerSeparator) {
                val innerStrokePx = 1.dp.toPx()
                drawFocusOutline(
                    shape = shape,
                    color = colors.canvas,
                    strokeWidthPx = innerStrokePx,
                    insetPx = outerStrokePx + innerStrokePx * 0.5f,
                )
            }
            drawFocusOutline(
                shape = shape,
                color = colors.accent,
                strokeWidthPx = outerStrokePx,
                insetPx = outerStrokePx * 0.5f,
            )
        }
}

private fun ContentDrawScope.drawFocusOutline(
    shape: Shape,
    color: Color,
    strokeWidthPx: Float,
    insetPx: Float,
) {
    val stroke = Stroke(width = strokeWidthPx)
    when (val outline = shape.createOutline(size, layoutDirection, this)) {
        is Outline.Rounded -> {
            val r = outline.roundRect
            val left = r.left + insetPx
            val top = r.top + insetPx
            val right = (r.right - insetPx).coerceAtLeast(left)
            val bottom = (r.bottom - insetPx).coerceAtLeast(top)
            val shrunk =
                RoundRect(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    topLeftCornerRadius = r.topLeftCornerRadius.shrink(insetPx),
                    topRightCornerRadius = r.topRightCornerRadius.shrink(insetPx),
                    bottomRightCornerRadius = r.bottomRightCornerRadius.shrink(insetPx),
                    bottomLeftCornerRadius = r.bottomLeftCornerRadius.shrink(insetPx),
                )
            drawOutline(Outline.Rounded(shrunk), color = color, style = stroke)
        }

        is Outline.Rectangle -> {
            val rect = outline.rect
            val left = rect.left + insetPx
            val top = rect.top + insetPx
            val right = (rect.right - insetPx).coerceAtLeast(left)
            val bottom = (rect.bottom - insetPx).coerceAtLeast(top)
            drawOutline(Outline.Rectangle(Rect(left, top, right, bottom)), color = color, style = stroke)
        }

        is Outline.Generic -> {
            if (size.width > insetPx * 2f && size.height > insetPx * 2f) {
                inset(insetPx) {
                    drawOutline(shape.createOutline(size, layoutDirection, this), color = color, style = stroke)
                }
            }
        }
    }
}

private fun CornerRadius.shrink(delta: Float): CornerRadius = CornerRadius((x - delta).coerceAtLeast(0f), (y - delta).coerceAtLeast(0f))

@Composable
internal fun Modifier.pressScale(
    source: MutableInteractionSource,
    tick: Boolean = false,
): Modifier {
    val reduced = KladdeTheme.reducedMotion
    val tactile = tick && LocalTactile.current
    val haptics = LocalHapticFeedback.current
    if (reduced && !tactile) return this
    val depth = remember(source, reduced, tactile) { Animatable(0f) }
    LaunchedEffect(source, reduced, tactile, haptics) {
        var activeAnimation: Job? = null
        source.interactions.filterIsInstance<PressInteraction>().collect { event ->
            // Capture live velocity before cancelling so Animatable retargets without losing momentum.
            val currentVelocity = depth.velocity
            when (event) {
                is PressInteraction.Press -> {
                    if (!reduced) {
                        activeAnimation?.cancel()
                        activeAnimation =
                            launch {
                                depth.animateTo(1f, PressDownSpring, initialVelocity = currentVelocity)
                            }
                    }
                }

                is PressInteraction.Release -> {
                    if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    if (!reduced) {
                        // Bounded velocity nudge if down/up arrive before the first frame advances.
                        val launchVelocity =
                            if (depth.value < 0.25f) {
                                maxOf(currentVelocity, QUICK_TAP_VELOCITY * (1f - depth.value))
                            } else {
                                currentVelocity
                            }
                        activeAnimation?.cancel()
                        activeAnimation =
                            launch {
                                depth.animateTo(0f, PressReleaseSpring, initialVelocity = launchVelocity)
                            }
                    }
                }

                is PressInteraction.Cancel -> {
                    if (!reduced) {
                        activeAnimation?.cancel()
                        activeAnimation =
                            launch {
                                depth.animateTo(0f, PressCancelSpring, initialVelocity = currentVelocity)
                            }
                    }
                }
            }
        }
    }
    if (reduced) return this
    return graphicsLayer {
        // Bound travel on wide rows so reading text stays stable.
        val travel = minOf(.06f, 6.dp.toPx() / size.width.coerceAtLeast(1f))
        scaleX = 1f - depth.value * travel
        scaleY = scaleX
    }
}

internal val LocalSheetDepth = compositionLocalOf<MutableState<Boolean>?> { null }
internal val LocalSheetFraction = compositionLocalOf<MutableFloatState?> { null }
internal val LocalTactile = compositionLocalOf { true }

@Composable
internal fun Modifier.sheetBackdropDepth(visible: Boolean): Modifier = sheetBackdropDepth(visible = visible, liveFraction = null)

@Composable
internal fun Modifier.sheetBackdropDepth(
    visible: Boolean,
    liveFraction: MutableFloatState?,
): Modifier {
    if (KladdeTheme.reducedMotion) return this
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    val target by rememberUpdatedState(if (visible) 1f else 0f)
    LaunchedEffect(liveFraction) {
        if (liveFraction == null) {
            snapshotFlow { target }.collectLatest { t ->
                progress.animateTo(t, SheetBackdropSpring)
            }
            return@LaunchedEffect
        }
        snapshotFlow { liveFraction.floatValue to target }.collectLatest { (raw, t) ->
            if (!raw.isNaN()) {
                // Mirror the live fraction into progress so disposal/handoff always resumes cleanly.
                progress.snapTo(raw.coerceIn(0f, 1f))
            } else {
                progress.animateTo(t, SheetBackdropSpring)
            }
        }
    }
    val rounded = remember { RoundedCornerShape(18.dp) }
    return background(KladdeTheme.colors.canvas).graphicsLayer {
        val live = liveFraction?.floatValue ?: Float.NaN
        val p = if (!live.isNaN()) live.coerceIn(0f, 1f) else progress.value
        scaleX = 1f - .04f * p
        scaleY = scaleX
        shape = rounded
        clip = scaleX < .999f
    }
}
