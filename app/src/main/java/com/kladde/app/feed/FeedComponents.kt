package com.kladde.app.feed

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.DaySummaryPill
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeDottedRule
import com.kladde.app.design.KladdeMark
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.design.pressScale
import com.kladde.app.tagging.TagPill

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedToolbar(
    owner: String,
    avatar: ImageBitmap?,
    actions: FeedActions,
    onJump: () -> Unit,
) {
    val profile: @Composable () -> Unit = {
        FloatingIconButton(actions.profile, stringResource(R.string.feed_profile)) {
            FeedAvatar(owner, avatar, 36.dp)
        }
    }
    val title: @Composable () -> Unit = {
        BasicText(
            stringResource(R.string.feed_title),
            Modifier.semantics { heading() },
            style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
        )
    }
    BoxWithConstraints(
        Modifier
            .widthIn(max = KladdeSpacing.maxContentWidth)
            .fillMaxWidth()
            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
    ) {
        if (maxWidth < 320.dp || LocalDensity.current.fontScale > 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    profile()
                    FeedRecallButtons(actions)
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    title()
                    FeedJumpButton(onJump)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                profile()
                Column(Modifier.weight(1f)) {
                    title()
                    FeedJumpButton(onJump)
                }
                FeedRecallButtons(actions)
            }
        }
    }
}

@Composable
private fun FeedRecallButtons(actions: FeedActions) {
    if (actions.search != null || actions.calendar != null) {
        FloatingPanel(shape = CircleShape, elevation = 2.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                actions.search?.let { action ->
                    FeedIconButton(stringResource(R.string.feed_search), action) { DesignGlyph(DesignIcon.Search) }
                }
                actions.calendar?.let { action ->
                    FeedIconButton(stringResource(R.string.feed_calendar), action) { DesignGlyph(DesignIcon.Calendar) }
                }
            }
        }
    }
}

@Composable
private fun FeedJumpButton(onJump: () -> Unit) {
    val colors = KladdeTheme.colors
    val label = stringResource(R.string.feed_jump)
    val source = remember { MutableInteractionSource() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        Modifier
            .sizeIn(minWidth = KladdeSpacing.minTouchTarget, minHeight = KladdeSpacing.minTouchTarget)
            .pressScale(source)
            .clip(CircleShape)
            .clickable(interactionSource = source, role = Role.Button, onClick = onJump)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .background(colors.chipBackground, CircleShape)
                .border(1.dp, colors.controlOutline, CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(
                label,
                Modifier.weight(1f, fill = false),
                style = KladdeTheme.typography.chip.copy(color = colors.mainText),
            )
            Box(Modifier.rotate(if (rtl) -90f else 90f)) {
                DesignGlyph(DesignIcon.Chevron, size = 14.dp, color = colors.secondaryText)
            }
        }
    }
}

private val dayShape = RoundedCornerShape(22.dp)
private val dayMorphMotion = spring<Float>(dampingRatio = .89f, stiffness = 460f)
private val dayMorphSize = spring<IntSize>(dampingRatio = .92f, stiffness = 390f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedDayHeader(
    day: FeedDaySummary,
    clock: FeedClock,
    actions: FeedActions,
    openJump: () -> Unit,
    pull: DayPull? = null,
) {
    var options by remember(day.day) { mutableStateOf(false) }
    var localExpanded by remember(day.day) { mutableStateOf(false) }
    val expanded = pull?.expanded ?: localExpanded
    val toggle = { if (pull != null) pull.toggle() else localExpanded = !localExpanded }
    val colors = KladdeTheme.colors
    val reduced = KladdeTheme.reducedMotion
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val origin = TransformOrigin(if (rtl) 1f else 0f, 0f)
    val date = clock.date(day.day)
    val label = clock.relativeDate(day.day, stringResource(R.string.label_today), stringResource(R.string.label_yesterday))
    val count = pluralStringResource(R.plurals.feed_entries_count, day.entries, day.entries)
    val photoCount = if (day.photos > 0) pluralStringResource(R.plurals.feed_photos_count, day.photos, day.photos) else null
    val spokenDay = if (label == date) date else "$label, $date"
    val spoken =
        if (photoCount == null) {
            stringResource(R.string.feed_day_summary, spokenDay, count)
        } else {
            stringResource(R.string.feed_day_summary_photos, spokenDay, count, photoCount)
        }

    Box(
        Modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .notebookDotGrid()
            .padding(vertical = 8.dp),
    ) {
        AnimatedContent(
            targetState = expanded,
            modifier =
                Modifier
                    .graphicsLayer {
                        val swell = if (reduced || pull == null || expanded) 1f else 1f + .035f * pull.progress
                        transformOrigin = TransformOrigin(origin.pivotFractionX, .5f)
                        scaleX = swell
                        scaleY = swell
                    }.clip(dayShape),
            transitionSpec = {
                if (reduced) {
                    (EnterTransition.None togetherWith ExitTransition.None).using(null)
                } else {
                    val enter = fadeIn(dayMorphMotion) + scaleIn(dayMorphMotion, initialScale = .96f, transformOrigin = origin)
                    val exit = fadeOut(dayMorphMotion) + scaleOut(dayMorphMotion, targetScale = .96f, transformOrigin = origin)
                    (enter togetherWith exit).using(SizeTransform(clip = false) { _, _ -> dayMorphSize })
                }
            },
            label = "DaySummaryMorph",
        ) { open ->
            if (open) {
                FloatingPanel(Modifier.fillMaxWidth(), shape = dayShape, elevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                BasicText(date, style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText))
                                BasicText(
                                    stringResource(R.string.feed_day_summary, label, count),
                                    modifier = Modifier.semantics { heading() },
                                    style = KladdeTheme.typography.section.copy(color = colors.mainText),
                                )
                                photoCount?.let {
                                    BasicText(
                                        it,
                                        style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                                    )
                                }
                            }
                            FloatingIconButton(toggle, stringResource(R.string.action_close)) { DesignGlyph(DesignIcon.Close) }
                        }
                        KladdeDottedRule()
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            actions.addOnDay?.let { openDay ->
                                KladdeSecondaryButton(stringResource(R.string.feed_add_on_day), { openDay(day.day) })
                            }
                            val openDay = actions.openDay
                            if (openDay != null) {
                                KladdeSecondaryButton(stringResource(R.string.feed_open_day), { openDay(day.day) })
                            } else {
                                KladdeSecondaryButton(stringResource(R.string.feed_jump), openJump)
                            }
                            actions.openDayMood?.let { open ->
                                KladdeSecondaryButton(stringResource(R.string.mood_detail_daily), { open(day.day) })
                            }
                        }
                    }
                }
            } else {
                val optionsLabel = stringResource(R.string.feed_day_options)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DaySummaryPill(
                        dayLabel = label,
                        entryCount = day.entries,
                        photoCount = day.photos,
                        modifier = Modifier.weight(1f, fill = false),
                        accessibleSummary = spoken,
                        isHeading = true,
                        onLongClickLabel = optionsLabel,
                        onLongClick = { options = true },
                        onClick = { actions.openDay?.invoke(day.day) ?: toggle() },
                    )
                    Box {
                        FeedOverflowButton(optionsLabel) { options = true }
                        if (options) {
                            DropdownMenu(expanded = true, onDismissRequest = { options = false }) {
                                FeedMenuItem(R.string.feed_jump) {
                                    options = false
                                    openJump()
                                }
                                actions.openDayMood?.let { open ->
                                    FeedMenuItem(R.string.mood_detail_daily) {
                                        options = false
                                        open(day.day)
                                    }
                                }
                                actions.addOnDay?.let { add ->
                                    FeedMenuItem(R.string.feed_add_on_day) {
                                        options = false
                                        add(day.day)
                                    }
                                }
                                actions.mapDay?.let { map ->
                                    FeedMenuItem(R.string.feed_view_map) {
                                        options = false
                                        map(day.day)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedEntryRow(
    entry: EntryEntity,
    owner: String,
    avatar: ImageBitmap?,
    clock: FeedClock,
    onOpen: ((String) -> Unit)?,
    continuesDay: Boolean,
    parentQuote: FeedParentQuote? = null,
    onOpenMood: ((entryId: String, savedDay: String) -> Unit)? = null,
    tags: List<FeedTag> = emptyList(),
    onEditTags: ((String) -> Unit)? = null,
    onOpenTag: ((String) -> Unit)? = null,
    attachments: FeedAttachmentCounts? = null,
) {
    var options by remember(entry.id) { mutableStateOf(false) }
    val colors = KladdeTheme.colors
    val typography = KladdeTheme.typography
    val face = 32.dp
    val node = entry.mood?.let(colors::moodFill)
    Row(
        modifier =
            Modifier.fillMaxWidth().padding(top = 12.dp).drawWithCache {
                val x = if (layoutDirection == LayoutDirection.Ltr) face.toPx() / 2f else size.width - face.toPx() / 2f
                val start = (face + 10.dp).toPx()
                val end = (size.height - 4.dp.toPx()).coerceAtLeast(start)
                val dash = PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 4.dp.toPx()), 0f)
                onDrawBehind {
                    if (continuesDay && end > start) {
                        drawLine(
                            colors.controlOutline.copy(alpha = .52f),
                            Offset(x, start),
                            Offset(x, end),
                            strokeWidth = 1.15.dp.toPx(),
                            cap = StrokeCap.Round,
                            pathEffect = dash,
                        )
                    }
                    if (node != null && size.height > start) {
                        drawCircle(node, radius = 2.8.dp.toPx(), center = Offset(x, start))
                    }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.avatarGap),
    ) {
        Box(Modifier.padding(top = 3.dp)) { FeedAvatar(owner, avatar, face) }
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(owner, style = typography.rowTitle.copy(color = colors.mainText))
                    BasicText(clock.time(entry.minute), style = typography.monoMeta.copy(color = colors.secondaryText))
                    if (entry.bookmarkedMs != null) {
                        Box(Modifier.testTag("feed-saved-mark")) {
                            DesignGlyph(DesignIcon.BookmarkFilled, size = 14.dp, color = colors.secondaryText)
                        }
                    }
                }
                if (onOpen != null) {
                    Box {
                        val menuLabel =
                            stringResource(
                                if (entry.bookmarkedMs == null) R.string.feed_entry_options else R.string.feed_entry_options_bookmarked,
                            )
                        FeedOverflowButton(menuLabel) { options = true }
                        if (options) {
                            DropdownMenu(expanded = true, onDismissRequest = { options = false }) {
                                FeedMenuItem(R.string.feed_open_entry) {
                                    options = false
                                    onOpen(entry.id)
                                }
                                if (onEditTags != null) {
                                    FeedMenuItem(R.string.tag_edit) {
                                        options = false
                                        onEditTags(entry.id)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .then(
                        if (onOpen == null) {
                            Modifier
                        } else {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.feed_open_entry),
                            ) { onOpen(entry.id) }
                        },
                    ).padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (entry.body.isNotBlank()) BasicText(entry.body, style = typography.body.copy(color = colors.mainText))
                if (entry.body.isBlank() && entry.mood == null && attachments == null) {
                    BasicText(stringResource(R.string.feed_has_attachment), style = typography.body.copy(color = colors.secondaryText))
                }
                if (attachments != null) {
                    FeedAttachmentLabels(attachments)
                }
                if (entry.mood != null || tags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        entry.mood?.let { mood ->
                            MetadataPill(
                                label = stringResource(moodLabelRes(mood)),
                                backgroundColor = colors.moodFill(mood).copy(alpha = .20f),
                                borderTint = colors.moodFill(mood).copy(alpha = .52f),
                                leading = { MoodFaceReactive(mood, size = 16.dp, announce = false) },
                                onClick = onOpenMood?.let { open -> { open(entry.id, entry.localDay) } },
                            )
                        }
                        for (tag in tags) {
                            TagPill(tag.name, tag.emoji, onOpenTag?.let { open -> { open(tag.tagId) } })
                        }
                    }
                }
            }
            if (parentQuote != null) {
                FloatingPanel(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(18.dp),
                    elevation = 0.dp,
                    elevated = false,
                    reflectedMood = null,
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .then(
                                if (onOpen == null) {
                                    Modifier
                                } else {
                                    Modifier.clickable(
                                        role = Role.Button,
                                        onClickLabel = stringResource(R.string.feed_open_entry),
                                    ) { onOpen(parentQuote.rootId) }
                                },
                            ).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            stringResource(R.string.social_original_entry),
                            style = typography.monoMeta,
                            color = colors.secondaryText,
                        )
                        Text(
                            parentQuote.body.ifBlank { stringResource(R.string.social_entry_without_text) },
                            style = typography.body,
                            color = colors.mainText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            KladdeDottedRule(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeedEmpty() {
    Column(
        Modifier.fillMaxWidth().padding(top = 54.dp, bottom = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        KladdeMark(size = 44.dp)
        Spacer(Modifier.height(12.dp))
        BasicText(stringResource(R.string.app_name), style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText))
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.feed_empty_hint),
            style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.secondaryText, textAlign = TextAlign.Center),
        )
    }
}

@Composable
internal fun FeedComposerEntryPoint(onClick: () -> Unit) {
    FloatingPanel(
        Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .padding(horizontal = KladdeSpacing.composerInset, vertical = 8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = KladdeSpacing.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesignGlyph(DesignIcon.Add)
            BasicText(
                stringResource(R.string.feed_write),
                style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.secondaryText),
            )
        }
    }
}

@Composable
private fun FeedAvatar(
    owner: String,
    avatar: ImageBitmap?,
    size: Dp,
) {
    if (avatar == null) {
        AvatarBadge(
            owner,
            modifier = Modifier.clearAndSetSemantics { },
            size = size,
            backgroundColor = Color(0xFFCCE6F7),
            textColor = Color(0xFF153B51),
        )
    } else {
        Image(avatar, null, Modifier.size(size).clip(CircleShape), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun FeedOverflowButton(
    label: String,
    onClick: () -> Unit,
) {
    val color = KladdeTheme.colors.secondaryText
    FeedIconButton(label, onClick) {
        Canvas(Modifier.size(20.dp)) {
            for (position in -1..1) {
                drawCircle(color, radius = 1.5.dp.toPx(), center = Offset(center.x + position * 5.dp.toPx(), center.y))
            }
        }
    }
}

@Composable
private fun FeedAttachmentLabels(counts: FeedAttachmentCounts) {
    val labels = mutableListOf<String>()
    if (counts.photos > 0) labels += pluralStringResource(R.plurals.feed_photos_count, counts.photos, counts.photos)
    if (counts.voiceNotes > 0) labels += pluralStringResource(R.plurals.feed_voice_count, counts.voiceNotes, counts.voiceNotes)
    if (counts.other > 0) labels += stringResource(R.string.feed_has_attachment)
    if (labels.isNotEmpty()) {
        BasicText(
            labels.joinToString(" · "),
            style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
        )
    }
}

@Composable
private fun FeedIconButton(
    label: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(KladdeSpacing.minTouchTarget)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { icon() }
}

@Composable
private fun FeedMenuItem(
    label: Int,
    onClick: () -> Unit,
) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick)
}
