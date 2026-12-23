package com.kladde.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.BuildConfig
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeDottedRule
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalSheetDepth
import com.kladde.app.design.LocalSheetFraction
import com.kladde.app.design.LocalTactile
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.design.pressScale
import com.kladde.app.design.sheetBackdropDepth
import com.kladde.app.design.staggeredEntrance
import com.kladde.app.vault.LockTimeout

@Composable
internal fun SettingsScreen(
    settings: JournalSettings,
    busy: Boolean,
    error: Int?,
    onUpdatePortable: (PortablePreferences) -> Unit,
    onUpdateSecurity: (LocalSecurityPreferences) -> Unit,
    onLockNow: () -> Unit,
    onRestore: () -> Unit,
    onClose: () -> Unit,
    onSources: (() -> Unit)? = null,
    onReminders: (() -> Unit)? = null,
    onReadableExport: (() -> Unit)? = null,
    onBackup: (() -> Unit)? = null,
) {
    val portable = settings.portable
    val security = settings.security
    val enabled = !busy
    var information by remember { mutableStateOf<SettingsInformation?>(null) }
    val sheetDepth = remember { mutableStateOf(false) }
    val sheetFraction = remember { mutableFloatStateOf(Float.NaN) }
    CompositionLocalProvider(
        LocalSheetDepth provides sheetDepth,
        LocalSheetFraction provides sheetFraction,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .sheetBackdropDepth(
                    sheetDepth.value,
                    sheetFraction,
                ).background(KladdeTheme.colors.canvas)
                .notebookDotGrid()
                .safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
                SheetHeader(stringResource(R.string.guard_settings), onClose)
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    SettingsFeedback(busy, error)

                    SettingsGroup(R.string.settings_appearance, index = 0) {
                        Choice(R.string.settings_theme, portable.resolvedThemeMode(), themeChoices, enabled) {
                            onUpdatePortable(portable.copy(themeMode = it.code))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Choice(R.string.settings_language, portable.resolvedLanguage(), languageChoices, enabled) {
                            onUpdatePortable(portable.copy(language = it.code))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Choice(R.string.settings_units, portable.resolvedTemperatureUnit(), unitChoices, enabled) {
                            onUpdatePortable(portable.copy(temperatureUnit = it.code))
                        }
                    }

                    SettingsGroup(R.string.settings_writing, index = 1) {
                        Toggle(R.string.settings_prompt_mood, portable.promptMoodOnSave, enabled) {
                            onUpdatePortable(portable.copy(promptMoodOnSave = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_prompt_tags, portable.promptTagsOnSave, enabled) {
                            onUpdatePortable(portable.copy(promptTagsOnSave = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_keyboard, portable.composerShortcutsEnabled, enabled) {
                            onUpdatePortable(portable.copy(composerShortcutsEnabled = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_photo_time, portable.usePhotoTimestamp, enabled) {
                            onUpdatePortable(portable.copy(usePhotoTimestamp = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_remember_location, portable.rememberLocationOnPost, enabled) {
                            onUpdatePortable(portable.copy(rememberLocationOnPost = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_save_haptics, portable.hapticsEnabled, enabled) {
                            onUpdatePortable(portable.copy(hapticsEnabled = it))
                        }
                    }

                    SettingsGroup(R.string.guard_privacy, index = 2) {
                        Choice(R.string.guard_lock_interval, security.resolvedLockTimeout(), lockChoices, enabled) {
                            onUpdateSecurity(security.copy(lockTimeoutCode = it.name))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.guard_block_screenshots, security.screenshotBlockingEnabled, enabled) {
                            onUpdateSecurity(security.copy(screenshotBlockingEnabled = it))
                        }
                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        Note(stringResource(R.string.guard_recents_private))
                        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp, top = 4.dp)) {
                            KladdeSecondaryButton(stringResource(R.string.guard_lock_now), onLockNow)
                        }
                    }

                    SettingsGroup(R.string.settings_sources, index = 3) {
                        if (onSources == null) {
                            Note(stringResource(R.string.settings_sources_off))
                        } else {
                            TextRow(stringResource(R.string.source_title), null, enabled, onSources)
                        }
                    }

                    SettingsGroup(R.string.settings_shortcuts_group, index = 4) {
                        if (onReminders != null) {
                            TextRow(stringResource(R.string.reminder_title), null, enabled, onReminders)
                            KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        }
                        TextRow(stringResource(R.string.settings_shortcut_help), null, enabled) {
                            information = SettingsInformation.Shortcuts
                        }
                    }

                    SettingsGroup(R.string.settings_data, index = 5) {
                        if (onReadableExport != null) {
                            TextRow(stringResource(R.string.export_title), null, enabled, onReadableExport)
                            KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        }
                        if (onBackup != null) {
                            TextRow(stringResource(R.string.backup_title), null, enabled, onBackup)
                            KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                        }
                        TextRow(stringResource(R.string.guard_restore), null, enabled, onRestore)
                    }

                    SettingsGroup(R.string.settings_about, index = 6) {
                        Note(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME))
                        Note(stringResource(R.string.settings_about_local))
                        Note(stringResource(R.string.settings_online_disclosure, stringResource(R.string.source_title)))
                        TextRow(stringResource(R.string.settings_licenses_credits), null, enabled) {
                            information = SettingsInformation.Credits
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        information?.let { SettingsInformationSheet(it, onClose = { information = null }) }
    }
}

private val themeChoices =
    mapOf(
        AppThemeMode.SYSTEM to R.string.settings_system,
        AppThemeMode.LIGHT to R.string.settings_light,
        AppThemeMode.DARK to R.string.settings_dark,
    )
private val languageChoices =
    mapOf(
        AppLanguage.SYSTEM to R.string.settings_system,
        AppLanguage.EN to R.string.settings_english,
        AppLanguage.DE to R.string.settings_german,
        AppLanguage.ES to R.string.settings_spanish,
    )
private val unitChoices =
    mapOf(
        TemperatureUnit.CELSIUS to R.string.settings_celsius,
        TemperatureUnit.FAHRENHEIT to R.string.settings_fahrenheit,
    )
private val lockChoices =
    mapOf(
        LockTimeout.IMMEDIATE to R.string.guard_immediate,
        LockTimeout.THIRTY_SECONDS to R.string.guard_thirty_seconds,
        LockTimeout.ONE_MINUTE to R.string.guard_one_minute,
        LockTimeout.FIVE_MINUTES to R.string.guard_five_minutes,
    )

@Composable
private fun SettingsGroup(
    title: Int,
    index: Int,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().staggeredEntrance(index),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            stringResource(title).uppercase(),
            Modifier.padding(start = 6.dp).semantics { heading() },
            style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.secondaryText),
        )
        FloatingPanel(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            elevation = 2.dp,
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Note(text: String) {
    BasicText(
        text,
        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
    )
}

@Composable
private fun <T> Choice(
    title: Int,
    value: T,
    options: Map<T, Int>,
    enabled: Boolean,
    onSelect: (T) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    TextRow(stringResource(title), stringResource(options.getValue(value)), enabled) { choosing = true }
    if (choosing) {
        val colors = KladdeTheme.colors
        val haptics = LocalHapticFeedback.current
        val tactile = LocalTactile.current
        KladdeChooserSheet(
            title = stringResource(title),
            onCancel = { choosing = false },
        ) {
            Column(
                Modifier.fillMaxWidth().selectableGroup().padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                options.forEach { (choice, label) ->
                    val selected = choice == value
                    val source = remember(choice) { MutableInteractionSource() }
                    FloatingPanel(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .pressScale(source)
                                .heightIn(min = KladdeSpacing.minTouchTarget)
                                .clip(RoundedCornerShape(16.dp))
                                .selectable(
                                    selected = selected,
                                    interactionSource = source,
                                    indication = null,
                                    role = Role.RadioButton,
                                ) {
                                    if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    choosing = false
                                    if (choice != value) onSelect(choice)
                                },
                        shape = RoundedCornerShape(16.dp),
                        elevation = 2.dp,
                        borderColor = if (selected) colors.accent else colors.hairline,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RowLabel(stringResource(label))
                            if (selected) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(colors.accent))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextRow(
    title: String,
    current: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .pressScale(source)
            .clickable(interactionSource = source, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowLabel(title)
            current?.let { BasicText(it, style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText)) }
        }
        DesignGlyph(DesignIcon.Chevron, size = 14.dp, color = KladdeTheme.colors.secondaryText)
    }
}

@Composable
private fun Toggle(
    title: Int,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Switch) { next ->
                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onChange(next)
            }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.weight(1f)) { RowLabel(stringResource(title)) }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun RowLabel(text: String) {
    BasicText(text, style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText))
}
