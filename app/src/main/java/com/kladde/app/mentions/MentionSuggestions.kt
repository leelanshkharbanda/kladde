package com.kladde.app.mentions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeDottedRule
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.TextSpan
import kotlinx.coroutines.CancellationException

@Composable
internal fun MentionSuggestionCard(
    prompt: MentionPrompt,
    matchedText: String,
    isNamePrompt: Boolean,
    enabled: Boolean,
    loadAvatar: (suspend (String) -> ImageBitmap?)? = null,
    onSelect: (MentionChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val cardDescription = stringResource(R.string.mentions_suggestions)
    FloatingPanel(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("mention-suggestions")
                .semantics { contentDescription = cardDescription },
        shape = RoundedCornerShape(18.dp),
        elevation = 4.dp,
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 216.dp)) {
            if (isNamePrompt) {
                item(key = "title") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.mentions_link_name, matchedText),
                            style = type.chip,
                            color = colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismiss, enabled = enabled) {
                            Text(stringResource(R.string.action_cancel), style = type.chip)
                        }
                    }
                }
            }
            if (prompt.choices.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.mentions_empty),
                        style = type.secondary,
                        color = colors.secondaryText,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            } else {
                items(prompt.choices, key = { choice ->
                    when (choice) {
                        is MentionChoice.Existing -> "person:${choice.person.id}"
                        is MentionChoice.Create -> "create"
                    }
                }) { choice ->
                    if (isNamePrompt || choice != prompt.choices.first()) {
                        KladdeDottedRule(Modifier.padding(horizontal = 12.dp))
                    }
                    when (choice) {
                        is MentionChoice.Existing -> {
                            ExistingMentionRow(
                                person = choice.person,
                                enabled = enabled,
                                loadAvatar = loadAvatar,
                                onClick = { onSelect(choice) },
                            )
                        }

                        is MentionChoice.Create -> {
                            CreateMentionRow(
                                handle = choice.handle,
                                enabled = enabled,
                                onClick = { onSelect(choice) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExistingMentionRow(
    person: MentionPerson,
    enabled: Boolean,
    loadAvatar: (suspend (String) -> ImageBitmap?)?,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val name = person.displayName?.takeIf { it.isNotBlank() }
    val avatar by key(person.id, person.avatarId, loadAvatar) {
        produceState<ImageBitmap?>(null) {
            val id = person.avatarId
            if (id == null || loadAvatar == null) return@produceState
            value =
                try {
                    loadAvatar(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
        }
    }
    val accessible =
        if (name != null) {
            stringResource(R.string.mentions_choice_a11y, name, person.handle)
        } else {
            "@${person.handle}"
        }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = accessible },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarBadge(
            label = name ?: person.handle,
            size = 32.dp,
            portrait = avatar?.let(::BitmapPainter),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = name ?: "@${person.handle}",
                style = type.rowTitle,
                color = colors.mainText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (name != null) {
                Text(
                    text = "@${person.handle}",
                    style = type.monoMeta,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CreateMentionRow(
    handle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val label = stringResource(R.string.mentions_create, handle)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            DesignGlyph(DesignIcon.Add, size = 16.dp, color = colors.accentInk)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = label,
                style = type.rowTitle,
                color = colors.accentInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.mentions_create_hint),
                style = type.secondary,
                color = colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun Modifier.mentionDecorations(
    layoutProvider: () -> TextLayoutResult?,
    body: String,
    dottedSpans: List<TextSpan>,
    dotColor: Color,
    linkedSpans: List<TextSpan>,
    linkedTint: Color,
): Modifier =
    if (dottedSpans.isEmpty() && linkedSpans.isEmpty()) {
        this
    } else {
        drawWithCache {
            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            val padX = 1.dp.toPx()
            val dash = if (dottedSpans.isEmpty()) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()), 0f)
            val stroke = 1.75.dp.toPx()
            val yOffset = 1.dp.toPx()
            onDrawWithContent {
                val layout = layoutProvider()
                val validLayout = layout?.takeIf { it.layoutInput.text.toString() == body }
                if (validLayout != null && linkedSpans.isNotEmpty()) {
                    for (span in linkedSpans) {
                        forEachLineSegment(validLayout, body.length, span) { left, right, top, bottom ->
                            drawRoundRect(
                                color = linkedTint,
                                topLeft = Offset(left - padX, top),
                                size = Size((right - left + padX * 2f).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f)),
                                cornerRadius = radius,
                            )
                        }
                    }
                }
                drawContent()
                if (validLayout != null && dash != null && dottedSpans.isNotEmpty()) {
                    for (span in dottedSpans) {
                        forEachLineSegment(validLayout, body.length, span) { left, right, _, bottom ->
                            val y = bottom - yOffset
                            drawLine(
                                color = dotColor,
                                start = Offset(left, y),
                                end = Offset(right, y),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                                pathEffect = dash,
                            )
                        }
                    }
                }
            }
        }
    }

private inline fun forEachLineSegment(
    layout: TextLayoutResult,
    textLength: Int,
    span: TextSpan,
    draw: (left: Float, right: Float, top: Float, bottom: Float) -> Unit,
) {
    if (span.start !in 0 until span.end || span.end > textLength) return
    val startLine = layout.getLineForOffset(span.start)
    val endLine = layout.getLineForOffset(span.end - 1)
    for (line in startLine..endLine) {
        val segStart = maxOf(span.start, layout.getLineStart(line))
        val segEnd = minOf(span.end, layout.getLineEnd(line, visibleEnd = true))
        if (segStart >= segEnd) continue
        val firstBox = layout.getBoundingBox(segStart)
        val lastBox = layout.getBoundingBox(segEnd - 1)
        val left = minOf(firstBox.left, lastBox.left)
        val right = maxOf(firstBox.right, lastBox.right)
        draw(left, right, layout.getLineTop(line), layout.getLineBottom(line))
    }
}
