package com.kladde.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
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
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalSheetDepth
import com.kladde.app.design.LocalSheetFraction
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.kladdeFocusRing
import com.kladde.app.design.sheetBackdropDepth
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

                    SettingsGroup(R.string.settings_appearance) {
                        Choice(R.string.settings_theme, portable.resolvedThemeMode(), themeChoices, enabled) {
                            onUpdatePortable(portable.copy(themeMode = it.code))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Choice(R.string.settings_language, portable.resolvedLanguage(), languageChoices, enabled) {
                            onUpdatePortable(portable.copy(language = it.code))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Choice(R.string.settings_units, portable.resolvedTemperatureUnit(), unitChoices, enabled) {
                            onUpdatePortable(portable.copy(temperatureUnit = it.code))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_solid_panels, portable.preferSolidPanels, enabled) {
                            onUpdatePortable(portable.copy(preferSolidPanels = it))
                        }
                    }

                    SettingsGroup(R.string.settings_writing) {
                        Toggle(R.string.settings_prompt_mood, portable.promptMoodOnSave, enabled) {
                            onUpdatePortable(portable.copy(promptMoodOnSave = it))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_prompt_tags, portable.promptTagsOnSave, enabled) {
                            onUpdatePortable(portable.copy(promptTagsOnSave = it))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_keyboard, portable.composerShortcutsEnabled, enabled) {
                            onUpdatePortable(portable.copy(composerShortcutsEnabled = it))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_save_haptics, portable.hapticsEnabled, enabled) {
                            onUpdatePortable(portable.copy(hapticsEnabled = it))
                        }
                    }

                    SettingsGroup(R.string.settings_attachment_context) {
                        Toggle(R.string.settings_photo_time, portable.usePhotoTimestamp, enabled) {
                            onUpdatePortable(portable.copy(usePhotoTimestamp = it))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.settings_remember_location, portable.rememberLocationOnPost, enabled) {
                            onUpdatePortable(portable.copy(rememberLocationOnPost = it))
                        }
                    }

                    SettingsGroup(R.string.guard_privacy) {
                        Choice(R.string.guard_lock_interval, security.resolvedLockTimeout(), lockChoices, enabled) {
                            onUpdateSecurity(security.copy(lockTimeoutCode = it.name))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Toggle(R.string.guard_block_screenshots, security.screenshotBlockingEnabled, enabled) {
                            onUpdateSecurity(security.copy(screenshotBlockingEnabled = it))
                        }
                        KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        Note(stringResource(R.string.guard_recents_private))
                        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp, top = 4.dp)) {
                            KladdeSecondaryButton(stringResource(R.string.guard_lock_now), onLockNow)
                        }
                    }

                    SettingsGroup(R.string.settings_sources) {
                        if (onSources == null) {
                            Note(stringResource(R.string.settings_sources_off))
                        } else {
                            TextRow(
                                stringResource(R.string.source_title),
                                stringResource(R.string.settings_source_scope),
                                enabled,
                                onSources,
                            )
                        }
                    }

                    SettingsGroup(R.string.settings_shortcuts_group) {
                        if (onReminders != null) {
                            TextRow(stringResource(R.string.reminder_title), null, enabled, onReminders)
                            KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        }
                        TextRow(stringResource(R.string.settings_shortcut_help), null, enabled) {
                            information = SettingsInformation.Shortcuts
                        }
                    }

                    SettingsGroup(R.string.settings_export_recovery) {
                        if (onReadableExport != null) {
                            TextRow(
                                stringResource(R.string.export_title),
                                stringResource(R.string.settings_export_scope),
                                enabled,
                                onReadableExport,
                            )
                            KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        }
                        if (onBackup != null) {
                            TextRow(
                                stringResource(R.string.backup_title),
                                stringResource(R.string.settings_backup_scope),
                                enabled,
                                onBackup,
                            )
                            KladdeHairline(Modifier.padding(horizontal = 16.dp))
                        }
                        TextRow(
                            stringResource(R.string.guard_restore),
                            stringResource(R.string.settings_restore_scope),
                            enabled,
                            onRestore,
                        )
                    }

                    SettingsGroup(R.string.settings_about) {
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
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            stringResource(title),
            Modifier.padding(start = 6.dp).semantics { heading() },
            style = KladdeTheme.typography.rowTitle.copy(color = KladdeTheme.colors.mainText),
        )
        FloatingPanel(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 0.dp,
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
        KladdeChooserSheet(
            title = stringResource(title),
            onCancel = { choosing = false },
        ) {
            Column(
                Modifier.fillMaxWidth().selectableGroup().padding(bottom = 14.dp),
            ) {
                options.forEach { (choice, label) ->
                    val selected = choice == value
                    val choiceShape = RoundedCornerShape(12.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .kladdeFocusRing(choiceShape)
                            .clip(choiceShape)
                            .then(if (selected) Modifier.background(colors.chipBackground) else Modifier)
                            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) {
                                choosing = false
                                if (choice != value) onSelect(choice)
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.weight(1f)) { RowLabel(stringResource(label)) }
                        RadioButton(selected = selected, onClick = null, enabled = enabled)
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
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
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
