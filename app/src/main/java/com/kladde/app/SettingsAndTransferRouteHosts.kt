package com.kladde.app

import android.Manifest
import android.app.Activity.RESULT_OK
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.kladde.app.backup.AndroidBackupDocument
import com.kladde.app.backup.BackupScreen
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.backup.newBackupDocumentIntent
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceSettingsScreen
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.events.AndroidCalendarProvider
import com.kladde.app.events.CalendarController
import com.kladde.app.events.CalendarSelectionSheet
import com.kladde.app.export.ReadableExportDocuments
import com.kladde.app.export.ReadableExportScreen
import com.kladde.app.export.RoomReadableExport
import com.kladde.app.importer.RestoreDocument
import com.kladde.app.importer.RestorePreviewScreen
import com.kladde.app.importer.restoreDocumentIntent
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.reminders.InlineReplyGrantMirror
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.reminders.ReminderScheduler
import com.kladde.app.reminders.RemindersScreen
import com.kladde.app.reminders.RemindersScreenState
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.OwnerSettingsState
import com.kladde.app.settings.SettingsScreen
import com.kladde.app.vault.VaultState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun MainActivity.SettingsRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    data: OwnerSettingsState,
    config: JournalSettings,
) {
    SettingsScreen(
        config,
        data.saving,
        data.error,
        onUpdatePortable = { updated -> editSettings { it.repository.updatePortablePreferences { updated } } },
        onUpdateSecurity = { updated ->
            if (updated.screenshotBlockingEnabled) {
                revealOnDraw?.removeListener()
                window.addFlags(FLAG_SECURE)
            }
            editSettings { it.repository.updateSecurityPreferences { updated } }
        },
        onLockNow = { lockNow() },
        onRestore = {
            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Restore)
        },
        onClose = navigation::back,
        onSources = { navigation.navigate(KladdeRoute.SourcesSettings) },
        onReminders = { navigation.navigate(KladdeRoute.RemindersSettings) },
        onReadableExport = { navigation.navigate(KladdeRoute.Export) },
        onBackup = { if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Backup) },
    )
    return
}

@Composable
internal fun MainActivity.BackupRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
    config: JournalSettings,
) {
    val scope = rememberCoroutineScope()
    val current = { scope.isActive && isCurrentEntryRoute(binding, route) }
    val captures = binding.backupCaptures
    val pending by captures.pendingCount.collectAsState()
    val inboxSession by remember(binding) {
        AndroidCaptureInboxHost.observeSessionFor(binding.vault)
    }.collectAsState(initial = AndroidCaptureInboxHost.sessionFor(binding.vault))
    LaunchedEffect(binding, captures) {
        if (current()) captures.refresh()
    }
    LaunchedEffect(inboxSession) {
        val activeSession = inboxSession ?: return@LaunchedEffect
        activeSession.pendingCount.collect { count ->
            if (current()) captures.syncFromSession(count)
        }
    }
    val write =
        remember(binding, route, scope) {
            VerifyBackup(RoomBackupSnapshot(binding.database, binding.vault, captures), current) { verifiedAt ->
                val secured = binding.repository.updateSecurityPreferences { it.copy(lastVerifiedBackupMs = verifiedAt) }
                if (current()) {
                    binding.state.value =
                        binding.state.value.copy(
                            settings =
                                binding.state.value.settings
                                    .copy(security = secured),
                        )
                }
            }
        }
    val expectedGeneration = binding.vault.generationId
    BackupScreen(
        config.security.lastVerifiedBackupMs,
        pending,
        createdBackupDocument,
        onChoose = {
            current() && captures.pendingCount.value == 0 &&
                openPrivatePicker(newBackupDocumentIntent(LocalDate.now())) { result ->
                    val active = ownerSettings.get() ?: return@openPrivatePicker
                    if (active.vault.generationId == expectedGeneration &&
                        isCurrentEntryRoute(active, KladdeRoute.Backup) &&
                        result.resultCode == RESULT_OK
                    ) {
                        createdBackupDocument = AndroidBackupDocument.fromCreatedDocument(this, result.data?.data)
                    }
                }
        },
        onForgetDocument = { createdBackupDocument = null },
        onResolvePending = { if (current()) captures.resolvePending() },
        write = write::write,
        onBack = { if (current()) navigation.back() },
    )
    return
}

@Composable
internal fun MainActivity.ExportRouteHost(
    binding: OwnerSettingsSession,
    config: JournalSettings,
) {
    val documents =
        remember(binding) {
            ReadableExportDocuments(RoomReadableExport(binding.database, binding.vault), contentResolver)
        }
    ReadableExportScreen(
        documents = documents,
        picked = pickedReadableExport?.takeIf { it.generation == binding.vault.generationId },
        onChoose = ::chooseReadableExport,
        onClearDestination = { pickedReadableExport = null },
        onClose = navigation::back,
    )
    return
}

@Composable
internal fun MainActivity.RemindersRouteHost(
    binding: OwnerSettingsSession,
    config: JournalSettings,
) {
    key(binding) {
        val scope = rememberCoroutineScope()
        val repository = binding.reminders
        val schedules by repository.observeReminders().collectAsState(initial = emptyList())
        val inlineEnabled by binding.inlineRepliesEnabled.collectAsState()
        val inboxSession by remember(binding) {
            AndroidCaptureInboxHost.observeSessionFor(binding.vault)
        }.collectAsState(initial = AndroidCaptureInboxHost.sessionFor(binding.vault))
        val pendingInlineCount by remember(inboxSession) {
            inboxSession?.pendingInlineCount
                ?: kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
        }.collectAsState()
        val inboxInlineFailures by remember(inboxSession) {
            inboxSession?.failedInlineCount
                ?: kotlinx.coroutines.flow.MutableStateFlow(0)
        }.collectAsState()
        val decodeInlineFailures by binding.inlineReplies.failedDecodeCount.collectAsState()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<Int?>(null) }
        RemindersScreen(
            state =
                RemindersScreenState(
                    schedules = schedules,
                    notificationsAllowed = remindersAllowed,
                    busy = busy,
                    error = error,
                    inlineCaptureEnabled = inlineEnabled,
                    pendingInlineCount = pendingInlineCount,
                    failedInlineCount = inboxInlineFailures + decodeInlineFailures,
                ),
            onSave = { id, minute, weekdays, enabled ->
                if (!busy) {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching { repository.save(id, minute, weekdays, enabled) }
                            .onFailure { error = R.string.reminder_save_failed }
                        busy = false
                    }
                }
            },
            onToggleEnabled = { id, enabled ->
                if (!busy) {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching { repository.setEnabled(id, enabled) }
                            .onFailure { error = R.string.reminder_save_failed }
                        busy = false
                    }
                }
            },
            onDelete = { id ->
                if (!busy) {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching { repository.delete(id) }
                            .onFailure { error = R.string.reminder_save_failed }
                        busy = false
                    }
                }
            },
            onRequestPermission = {
                launchPermissionFlow {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onOpenSettings = {
                val settingsIntent =
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    }
                runCatching { launchPermissionFlow { reminderSettingsLauncher.launch(settingsIntent) } }
                    .onFailure { error = R.string.source_open_failed }
            },
            onClose = navigation::back,
            onToggleInlineCapture = { targetEnabled ->
                if (!busy) {
                    busy = true
                    error = null
                    scope.launch {
                        val ok =
                            runCatching {
                                if (targetEnabled) {
                                    val grant =
                                        AndroidCaptureInboxHost.enableInlineReplies(
                                            context = applicationContext,
                                            database = binding.database,
                                            vault = binding.vault,
                                            visits =
                                                if (binding.sourceConsent.status(JournalSource.VISITS).enabled) {
                                                    binding.visits
                                                } else {
                                                    null
                                                },
                                            inlineReplies = binding.inlineReplies,
                                        ) ?: return@runCatching false
                                    val saved =
                                        InlineReplyGrantMirror
                                            .credentialProtected(applicationContext)
                                            ?.save(grant) == true
                                    if (!saved) {
                                        AndroidCaptureInboxHost.stopInlineReplies(applicationContext, binding.vault)
                                        return@runCatching false
                                    }
                                    binding.database.preferenceDao().put(
                                        com.kladde.app.database.VaultPreferenceEntity(
                                            ReminderInlineCapture.PREF_KEY,
                                            "1",
                                        ),
                                    )
                                    binding.inlineRepliesEnabled.value = true
                                    true
                                } else {
                                    InlineReplyGrantMirror.credentialProtected(applicationContext)?.clear()
                                    ReminderScheduler.clearDeliveredNotifications(applicationContext)
                                    val stopped =
                                        AndroidCaptureInboxHost.stopInlineReplies(
                                            applicationContext,
                                            binding.vault,
                                        )
                                    if (stopped) {
                                        binding.database.preferenceDao().put(
                                            com.kladde.app.database.VaultPreferenceEntity(
                                                ReminderInlineCapture.PREF_KEY,
                                                "0",
                                            ),
                                        )
                                        binding.inlineRepliesEnabled.value = false
                                    }
                                    stopped
                                }
                            }.getOrDefault(false)
                        if (!ok) error = R.string.reminder_inline_enable_failed
                        busy = false
                    }
                }
            },
        )
    }
    return
}

@Composable
internal fun MainActivity.SourcesSettingsRouteHost(
    binding: OwnerSettingsSession,
    data: OwnerSettingsState,
) {
    val states by binding.sourceConsent.states.collectAsState()
    val visits by binding.visitStatus.collectAsState()
    val visitSource = states.getValue(JournalSource.VISITS)
    val calendarAccess = states.getValue(JournalSource.CALENDAR).access
    var choosingCalendars by remember(binding) { mutableStateOf(false) }
    LaunchedEffect(calendarAccess) {
        if (calendarAccess != SourceAccess.READY) choosingCalendars = false
    }
    LaunchedEffect(binding, visitSource.revision, data.saving) {
        if (visitSource.enabled && !data.saving) {
            binding.visitStatus.value = visitActions(binding).inspect()
        }
    }
    SourceSettingsScreen(
        states,
        data.saving,
        data.error ?: R.string.source_open_failed.takeIf { sourceAccessFailed },
        ::changeSource,
        ::requestSourcePermissions,
        ::openSourceSettings,
        navigation::back,
        visitStatus = visits,
        onStartVisits = ::startVisits,
        onClearVisits = ::clearSavedVisits,
        onChooseCalendars = { choosingCalendars = true },
    )
    if (choosingCalendars && calendarAccess == SourceAccess.READY) {
        val calendar =
            remember(binding) {
                CalendarController(binding.sourceConsent, AndroidCalendarProvider(contentResolver))
            }
        CalendarSelectionSheet(
            controller = calendar,
            selections = binding.calendarSelections,
            isCurrent = {
                isCurrentEntryRoute(binding, KladdeRoute.SourcesSettings) &&
                    binding.sourceConsent.status(JournalSource.CALENDAR).access == SourceAccess.READY
            },
            onClose = { choosingCalendars = false },
        )
    }
    return
}

@Composable
internal fun MainActivity.RestoreRouteHost(
    route: KladdeRoute,
    binding: OwnerSettingsSession,
) {
    val generation = binding.vault.generationId
    RestorePreviewScreen(
        restoreDocument,
        choose = {
            isCurrentEntryRoute(binding, route) &&
                openPrivatePicker(restoreDocumentIntent()) { result ->
                    val active = ownerSettings.get() ?: return@openPrivatePicker
                    if (active.vault.generationId == generation && isCurrentEntryRoute(active, route) &&
                        result.resultCode == RESULT_OK
                    ) {
                        restoreDocument = RestoreDocument.fromPicker(this, result.data?.data)
                    }
                }
        },
        close = {
            restoreDocument = null
            if (isCurrentEntryRoute(binding, route)) navigation.back()
        },
        isCurrent = { isCurrentEntryRoute(binding, route) },
        replacement =
            restoreActions(firstJournal = false, backUpFirst = {
                if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Backup)
            }),
    )
    return
}

@Composable
internal fun MainActivity.PublicRestoreDestination() {
    key("public_restore") {
        KladdeScreenContainer(title = stringResource(R.string.restore_inspect_title)) {
            RestorePreviewScreen(
                restoreDocument,
                choose = {
                    if (!foregroundReady || publicRestoreState() == null || publicRestorePickerPending ||
                        waitingPublicRestore != null || restoreAuthentication?.isActive == true
                    ) {
                        false
                    } else {
                        restoreAuthenticationError = false
                        publicRestorePickerPending = true
                        try {
                            publicRestorePicker.launch(restoreDocumentIntent())
                            true
                        } catch (_: ActivityNotFoundException) {
                            publicRestorePickerPending = false
                            false
                        } catch (_: SecurityException) {
                            publicRestorePickerPending = false
                            false
                        }
                    }
                },
                close = ::closePublicRestore,
                isCurrent = { foregroundReady && publicRestoreState() != null },
                authenticationError = restoreAuthenticationError,
                replacement = restoreActions(firstJournal = publicRestoreState() == VaultState.New),
            )
        }
    }
}
