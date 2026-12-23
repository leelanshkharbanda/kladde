package com.kladde.app.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.ProfileEntity
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeMark
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeSprings
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.avatarInitial
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.design.pressScale
import com.kladde.app.design.staggeredEntrance
import com.kladde.app.profile.ProfileDayCount
import com.kladde.app.profile.ProfileFrequencyGraph
import com.kladde.app.profile.ProfileOverview
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun WelcomeScreen(
    onStartJournal: () -> Unit,
    onRestoreBackup: () -> Unit,
) {
    CenteredSetup {
        KladdeMark(size = 76.dp, tint = KladdeTheme.colors.accent, glyphColor = KladdeTheme.colors.canvas)
        SetupTitle(stringResource(R.string.app_name))
        SetupCopy(stringResource(R.string.settings_welcome_private))
        SetupCopy(stringResource(R.string.settings_welcome_backup))
        KladdePrimaryButton(stringResource(R.string.guard_start), onStartJournal, Modifier.fillMaxWidth())
        KladdeSecondaryButton(stringResource(R.string.guard_restore), onRestoreBackup, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun RestoreBackupEntry(onClose: () -> Unit) {
    CenteredSetup {
        SetupTitle(stringResource(R.string.guard_restore))
        SetupCopy(stringResource(R.string.settings_restore_unavailable))
        KladdeSecondaryButton(stringResource(R.string.action_close), onClose, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun OwnerIdentitySetupScreen(
    owner: ProfileEntity?,
    avatar: ImageBitmap?,
    busy: Boolean,
    error: Int?,
    onComplete: (String?) -> Unit,
    onChoosePhoto: (String) -> Unit,
    onRemovePhoto: () -> Unit,
    onClose: (() -> Unit)? = null,
) {
    val defaultName = stringResource(R.string.label_me)
    var name by remember(owner?.name) { mutableStateOf(owner?.name.orEmpty()) }
    CenteredSetup {
        OwnerAvatar(name.ifBlank { defaultName }, avatar)
        SetupTitle(stringResource(if (onClose == null) R.string.settings_identity_title else R.string.profile_edit_identity))
        SetupCopy(stringResource(R.string.settings_identity_hint))
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.codePointCount(0, it.length) <= 64) name = it },
            label = { Text(stringResource(R.string.settings_display_name)) },
            placeholder = { Text(defaultName) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !busy,
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    autoCorrectEnabled = false,
                ),
        )
        KladdeSecondaryButton(
            stringResource(if (owner?.avatarId == null) R.string.settings_choose_photo else R.string.settings_change_photo),
            { onChoosePhoto(name) },
            Modifier.fillMaxWidth(),
            enabled = !busy,
        )
        if (owner?.avatarId != null) {
            KladdeSecondaryButton(
                stringResource(R.string.settings_remove_photo),
                onRemovePhoto,
                Modifier.fillMaxWidth(),
                enabled = !busy,
            )
        }
        SettingsFeedback(busy, error)
        KladdePrimaryButton(
            stringResource(if (onClose == null) R.string.settings_open_journal else R.string.action_save),
            { onComplete(name) },
            Modifier.fillMaxWidth(),
            enabled = !busy,
        )
        if (onClose != null) {
            KladdeSecondaryButton(stringResource(R.string.action_cancel), onClose, Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (onClose == null && name.isBlank() && owner?.avatarId == null) {
            KladdeSecondaryButton(
                stringResource(R.string.action_skip),
                { onComplete(null) },
                Modifier.fillMaxWidth(),
                enabled = !busy,
            )
        }
    }
}

@Composable
internal fun OwnerHomeScreen(
    name: String,
    avatar: ImageBitmap?,
    empty: Boolean,
    onProfile: () -> Unit,
) {
    val colors = KladdeTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(KladdeSpacing.screenGutter),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            FloatingIconButton(
                onClick = onProfile,
                contentDescription = stringResource(R.string.guard_profile),
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                AvatarBadge(
                    label = name,
                    modifier = Modifier.clearAndSetSemantics {},
                    size = 36.dp,
                    backgroundColor = Color(0xFFCCE6F7),
                    textColor = Color(0xFF153B51),
                    portrait = avatar?.let { remember(it) { BitmapPainter(it) } },
                )
            }
            KladdeMark(Modifier.align(Alignment.Center), size = 28.dp)
        }
        Spacer(Modifier.height(54.dp))
        KladdeMark(size = 44.dp)
        Spacer(Modifier.height(10.dp))
        SetupTitle(stringResource(R.string.app_name))
        Spacer(Modifier.height(5.dp))
        SetupCopy(stringResource(if (empty) R.string.settings_empty_journal else R.string.guard_destination_unavailable))
    }
}

@Composable
internal fun OwnerProfileScreen(
    owner: ProfileEntity,
    avatar: ImageBitmap?,
    onSettings: () -> Unit,
    onClose: () -> Unit,
    onBookmarks: () -> Unit,
    scrollState: ScrollState = rememberScrollState(),
    activity: Result<ProfileOverview>? = null,
    onPeople: (() -> Unit)? = null,
    onTags: (() -> Unit)? = null,
    onMap: (() -> Unit)? = null,
    onStatistics: (() -> Unit)? = null,
    frequency: List<ProfileDayCount> = emptyList(),
    onActivityDay: ((LocalDate) -> Unit)? = null,
    onEditIdentity: (() -> Unit)? = null,
    onMemories: (() -> Unit)? = null,
) {
    val colors = KladdeTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
            SheetHeader(stringResource(R.string.guard_profile), onClose, trailing = {
                onEditIdentity?.let { edit ->
                    FloatingIconButton(edit, stringResource(R.string.profile_edit_identity)) { DesignGlyph(DesignIcon.Edit) }
                }
            })
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.staggeredEntrance(0)) {
                    OwnerAvatar(owner.name, avatar)
                }
                Column(
                    Modifier.staggeredEntrance(1),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SetupTitle(owner.name)
                    BasicText(
                        stringResource(R.string.settings_about_local),
                        style =
                            KladdeTheme.typography.secondary.copy(
                                color = colors.secondaryText,
                                textAlign = TextAlign.Center,
                            ),
                    )
                }
                val overview = activity?.getOrNull()
                if (overview != null) {
                    ProfilePublishedActivity(overview)
                } else if (activity?.isFailure == true) {
                    BasicText(
                        stringResource(R.string.profile_activity_unavailable),
                        style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                    )
                }
                if (onActivityDay != null) ProfileFrequencyGraph(frequency, onActivityDay)
                Spacer(Modifier.height(6.dp))
                if (onPeople != null) {
                    ProfileActionCard(
                        title = stringResource(R.string.people_title),
                        subtitle = stringResource(R.string.people_profile_subtitle),
                        icon = DesignIcon.Profile,
                        index = 2,
                        onClick = onPeople,
                    )
                }
                val nextIndex = if (onPeople == null) 2 else 3
                if (onTags != null) {
                    ProfileActionCard(
                        title = stringResource(R.string.album_tags_library),
                        subtitle = stringResource(R.string.album_tags_subtitle),
                        icon = DesignIcon.Tag,
                        index = nextIndex,
                        onClick = onTags,
                    )
                }
                ProfileActionCard(
                    title = stringResource(R.string.social_bookmarks),
                    subtitle = stringResource(R.string.social_bookmarks_profile_hint),
                    icon = DesignIcon.Bookmark,
                    index = nextIndex + if (onTags != null) 1 else 0,
                    onClick = onBookmarks,
                )
                val mapIndex = nextIndex + if (onTags != null) 2 else 1
                if (onMap != null) {
                    ProfileActionCard(
                        title = stringResource(R.string.maps_title_journal),
                        subtitle = stringResource(R.string.maps_profile_subtitle),
                        icon = DesignIcon.Grid,
                        index = mapIndex,
                        onClick = onMap,
                    )
                }
                val statisticsIndex = mapIndex + if (onMap != null) 1 else 0
                if (onStatistics != null) {
                    ProfileActionCard(
                        title = stringResource(R.string.profile_statistics),
                        subtitle = stringResource(R.string.profile_stats_description),
                        icon = DesignIcon.List,
                        index = statisticsIndex,
                        onClick = onStatistics,
                    )
                }
                val memoriesIndex = statisticsIndex + if (onStatistics != null) 1 else 0
                if (onMemories != null) {
                    ProfileActionCard(
                        title = stringResource(R.string.memories_title),
                        subtitle = stringResource(R.string.memories_profile_hint),
                        icon = DesignIcon.Calendar,
                        index = memoriesIndex,
                        onClick = onMemories,
                    )
                }
                ProfileActionCard(
                    title = stringResource(R.string.guard_settings),
                    subtitle =
                        listOf(R.string.settings_appearance, R.string.settings_writing, R.string.guard_privacy)
                            .map { stringResource(it) }
                            .joinToString(" · "),
                    icon = DesignIcon.Sliders,
                    index = memoriesIndex + if (onMemories != null) 1 else 0,
                    onClick = onSettings,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfilePublishedActivity(overview: ProfileOverview) {
    val style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText)
    val totals = overview.totals
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(pluralStringResource(R.plurals.profile_activity_posts, totals.postCount, totals.postCount), style = style)
        BasicText(pluralStringResource(R.plurals.profile_activity_days, totals.activeDays, totals.activeDays), style = style)
        BasicText(pluralStringResource(R.plurals.profile_activity_streak, overview.currentStreak, overview.currentStreak), style = style)
        BasicText(pluralStringResource(R.plurals.profile_activity_bookmarks, totals.bookmarkCount, totals.bookmarkCount), style = style)
    }
    if (totals.postCount == 0) {
        BasicText(
            stringResource(R.string.profile_activity_write_first),
            style = style.copy(textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun ProfileActionCard(
    title: String,
    subtitle: String,
    icon: DesignIcon,
    index: Int,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val highlight by animateFloatAsState(
        if (pressed && !KladdeTheme.reducedMotion) 1f else 0f,
        KladdeSprings.snappy,
        label = "ProfileCardPress",
    )
    val shape = RoundedCornerShape(22.dp)
    FloatingPanel(
        modifier =
            Modifier
                .fillMaxWidth()
                .staggeredEntrance(index)
                .pressScale(source, tick = true)
                .clip(shape)
                .clickable(interactionSource = source, role = Role.Button, onClick = onClick),
        shape = shape,
        elevation = 2.dp,
        pressHighlight = highlight,
        elevated = false,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.chipBackground)
                    .border(1.dp, colors.controlOutline.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                DesignGlyph(icon, size = 18.dp, color = colors.mainText)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(title, style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText))
                BasicText(subtitle, style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText))
            }
            DesignGlyph(DesignIcon.Chevron, size = 15.dp, color = colors.secondaryText)
        }
    }
}

@Composable
private fun CenteredSetup(content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(KladdeTheme.colors.canvas)
            .notebookDotGrid()
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = KladdeSpacing.maxContentWidth)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
private fun SetupTitle(text: String) {
    BasicText(
        text,
        Modifier.semantics { heading() },
        style = KladdeTheme.typography.hero.copy(color = KladdeTheme.colors.mainText, textAlign = TextAlign.Center),
    )
}

@Composable
private fun SetupCopy(text: String) {
    BasicText(
        text,
        style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.secondaryText, textAlign = TextAlign.Center),
    )
}

@Composable
private fun OwnerAvatar(
    name: String,
    image: ImageBitmap?,
) {
    val colors = KladdeTheme.colors
    Box(
        Modifier
            .size(KladdeSpacing.heroAvatar + 12.dp)
            .clip(CircleShape)
            .background(colors.raisedPanel)
            .border(1.dp, colors.controlOutline.copy(alpha = 0.72f), CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(KladdeSpacing.heroAvatar)
                .clip(CircleShape)
                .background(if (image == null) Color(0xFFCCE6F7) else colors.chipBackground),
            contentAlignment = Alignment.Center,
        ) {
            if (image == null) {
                val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
                val initial = remember(name, locale) { avatarInitial(name, locale) }
                BasicText(initial, style = KladdeTheme.typography.hero.copy(color = Color(0xFF153B51)))
            } else {
                Image(image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

@Composable
internal fun SettingsFeedback(
    busy: Boolean,
    error: Int?,
) {
    val message = error ?: if (busy) R.string.settings_saving else return
    BasicText(
        stringResource(message),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style =
            KladdeTheme.typography.secondary.copy(
                color = if (error == null) KladdeTheme.colors.secondaryText else KladdeTheme.colors.destructive,
            ),
    )
}
