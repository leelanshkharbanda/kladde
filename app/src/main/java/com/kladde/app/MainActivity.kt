package com.kladde.app

import android.Manifest
import android.app.KeyguardManager
import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.LocaleList
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.WindowCompat
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.kladde.app.audio.AndroidVoiceRecorder
import com.kladde.app.audio.VoiceComposerControls
import com.kladde.app.backup.AndroidBackupDocument
import com.kladde.app.backup.BackupScreen
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.backup.newBackupDocumentIntent
import com.kladde.app.calendar.SearchFilteredCalendar
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.consent.AndroidSourceAccess
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceSettingsScreen
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayJournal
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DaySource
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeDarkColors
import com.kladde.app.design.KladdeLightColors
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.detail.EntryEditScreen
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.events.AndroidCalendarProvider
import com.kladde.app.events.CalendarController
import com.kladde.app.events.CalendarSelectionSheet
import com.kladde.app.events.asReadOnlyIntent
import com.kladde.app.events.openCalendarSelections
import com.kladde.app.events.rememberDayCalendarOpener
import com.kladde.app.export.ExportApproval
import com.kladde.app.export.PickedReadableExport
import com.kladde.app.export.ReadableExportDocuments
import com.kladde.app.export.ReadableExportScreen
import com.kladde.app.export.RoomReadableExport
import com.kladde.app.feed.FeedActions
import com.kladde.app.feed.FeedPosition
import com.kladde.app.feed.FeedRepository
import com.kladde.app.feed.FeedScreen
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.gallery.DayGalleryViewer
import com.kladde.app.gallery.DayLibraryCount
import com.kladde.app.gallery.DayLibraryPhotoRow
import com.kladde.app.gallery.DayPhotoPaging
import com.kladde.app.gallery.GalleryAttachment
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.gallery.rememberDayPhotoLane
import com.kladde.app.health.AndroidHealthConnect
import com.kladde.app.health.DayHealthRow
import com.kladde.app.health.HealthAvailabilityNotices
import com.kladde.app.health.rememberDayHealthLane
import com.kladde.app.importer.RestoreDocument
import com.kladde.app.importer.RestorePreview
import com.kladde.app.importer.RestorePreviewScreen
import com.kladde.app.importer.RestoreReplacementActions
import com.kladde.app.importer.closeDetachedPreview
import com.kladde.app.importer.restoreDocumentIntent
import com.kladde.app.importer.sweepDetachedRestore
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.links.LinkPreviewSession
import com.kladde.app.links.openJournalBrowser
import com.kladde.app.maps.DayMapHeader
import com.kladde.app.maps.MapCameraStore
import com.kladde.app.maps.MapRepository
import com.kladde.app.maps.MapScope
import com.kladde.app.maps.MapScreen
import com.kladde.app.maps.MapTileSession
import com.kladde.app.maps.observeDayMapPreview
import com.kladde.app.media.MediaOwner
import com.kladde.app.memories.Anniversary
import com.kladde.app.memories.AnniversaryDateDialog
import com.kladde.app.memories.AnniversaryPostRow
import com.kladde.app.memories.MemoriesRepository
import com.kladde.app.memories.MemoriesScreen
import com.kladde.app.memories.groupMemories
import com.kladde.app.memories.rememberAnniversaryPhotos
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.mentions.observeMentionPeople
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.mooddetail.SavedMoodPanel
import com.kladde.app.mooddetail.SavedMoodPanelSheet
import com.kladde.app.navigation.GuardedPicker
import com.kladde.app.navigation.KladdeGuardHost
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.RouteSanitizer
import com.kladde.app.navigation.UnavailableRouteScreen
import com.kladde.app.navigation.blocksScreenshots
import com.kladde.app.people.PendingAvatarCrop
import com.kladde.app.people.PeopleDirectoryScreen
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonDetailScreen
import com.kladde.app.people.decodeAvatarSource
import com.kladde.app.photos.CameraConsentDialog
import com.kladde.app.photos.DraftCameraOutput
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoMetadata
import com.kladde.app.photos.PhotoPicker
import com.kladde.app.photos.PhotoRejection
import com.kladde.app.photos.PhotoRequest
import com.kladde.app.photos.PhotoSource
import com.kladde.app.photos.PhotoViewerDialog
import com.kladde.app.photos.closeCameraInput
import com.kladde.app.photos.mergePhotoMetadata
import com.kladde.app.placement.CurrentLocationAccess
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.profile.ProfileMonth
import com.kladde.app.profile.ProfileOverview
import com.kladde.app.profile.ProfileRepository
import com.kladde.app.profile.StatisticsPosition
import com.kladde.app.profile.StatisticsScreen
import com.kladde.app.reminders.InlineReplyGrantMirror
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.reminders.ReminderScheduler
import com.kladde.app.reminders.RemindersScreen
import com.kladde.app.reminders.RemindersScreenState
import com.kladde.app.restore.AndroidRestoreCoordinator
import com.kladde.app.restore.GenerationRecovery
import com.kladde.app.restore.ReplacementResult
import com.kladde.app.restore.ReplacementReview
import com.kladde.app.restore.RestoreCompletionDialog
import com.kladde.app.search.SearchActions
import com.kladde.app.search.SearchDates
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchScreen
import com.kladde.app.settings.AppLanguage
import com.kladde.app.settings.AppThemeMode
import com.kladde.app.settings.OwnerIdentitySetupScreen
import com.kladde.app.settings.OwnerProfileScreen
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.OwnerSettingsState
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.settings.SettingsScreen
import com.kladde.app.settings.TemperatureUnit
import com.kladde.app.settings.decodeAvatarBitmap
import com.kladde.app.settings.importOwnerPhoto
import com.kladde.app.settings.ownerAvatar
import com.kladde.app.settings.platformLocaleUpdate
import com.kladde.app.social.BookmarksScreen
import com.kladde.app.social.EntryPhotoShareHost
import com.kladde.app.social.EntryReplyScreen
import com.kladde.app.social.EntryTextShareHost
import com.kladde.app.social.PhotoShareConfirmation
import com.kladde.app.social.PreparedSharePhoto
import com.kladde.app.social.SharedPhotoProvider
import com.kladde.app.social.SocialRepository
import com.kladde.app.social.entryPhotoChooser
import com.kladde.app.social.entryTextChooser
import com.kladde.app.tagging.TaggingRepository
import com.kladde.app.tags.AlbumTagActions
import com.kladde.app.tags.AlbumTagDetailRoute
import com.kladde.app.tags.AlbumTagId
import com.kladde.app.tags.AlbumTagLibraryRoute
import com.kladde.app.tags.AlbumTagNavigationState
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.AndroidDeviceCredential
import com.kladde.app.vault.AndroidKeystoreKeyWrapper
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.visits.AndroidVisitOwnerActions
import com.kladde.app.visits.VisitCollectionStatus
import com.kladde.app.visits.observeVisitDayLane
import com.kladde.app.weather.DayWeather
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

class MainActivity : FragmentActivity() {
    private lateinit var vaultController: VaultController
    private lateinit var restoreCoordinator: AndroidRestoreCoordinator
    private lateinit var navigation: KladdeNavigationState
    private lateinit var content: ComposeView
    private lateinit var curtain: View
    private var revealOnDraw: OneShotPreDrawListener? = null
    private var windowShowsPrivate = false
    private var initialized by mutableStateOf(false)
    private var foregroundReady by mutableStateOf(false)
    private var windowFocused by mutableStateOf(false)
    private var presentationFailed by mutableStateOf(false)
    private var suppressAutoUnlock by mutableStateOf(false)
    private var pendingPermissionFlows = 0
    private var presentationTicket = 0
    private var pendingUnlockedPresentation: Int? = null
    private val ownerSettings = AtomicReference<OwnerSettingsSession?>()
    private var publicRestore by mutableStateOf(false)
    private var restoreDocument by mutableStateOf<RestoreDocument?>(null)
    private var waitingPublicRestore: RestoreDocument? = null
    private var authorizedPublicRestore: Pair<VaultState, RestoreDocument>? = null
    private var restoreAuthentication: Job? = null
    private var restoringReplacement: Job? = null
    private var restoreNotice: GenerationRecovery? = null
    private var verifiedRestoreCounts: RestorePreview? = null
    private var restoreCompletion by mutableStateOf<RestorePreview?>(null)
    private var restoreAuthenticationError by mutableStateOf(false)
    private var publicRestorePickerPending = false
    private val publicRestorePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val expected = publicRestorePickerPending
            publicRestorePickerPending = false
            if (expected && publicRestoreState() != null && result.resultCode == RESULT_OK) {
                waitingPublicRestore = RestoreDocument.fromPicker(this, result.data?.data)
                finishPublicRestoreSelection()
            }
        }
    private var photoPickerUnavailable by mutableStateOf(false)
    private var pendingPersonPhoto by mutableStateOf<PendingAvatarCrop?>(null)
    private var pickedReadableExport by mutableStateOf<PickedReadableExport?>(null)
    private var createdBackupDocument by mutableStateOf<AndroidBackupDocument?>(null)
    private var pendingComposerLaunch by mutableStateOf<ComposerLaunch?>(null)
    private var launchNonce = 0L
    private var authJob: Job? = null

    // The native window covers immediately; ordered lifecycle effects may close a database on IO.
    // This queue drains the final lock even after lifecycleScope is cancelled on destruction.
    private val vaultEvents = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val externalPicker = GuardedPicker<ActivityResult>()
    private val cameraResult = GuardedPicker<Unit>()
    private val locationPermissionGate = GuardedPicker<Map<String, Boolean>>()
    private var pickedDraftPhotos by mutableStateOf<PickedDraftPhotos?>(null)
    private var draftCamera by mutableStateOf<DraftCameraConsent?>(null)
    private var cameraOutput: DraftCameraOutput? = null
    private var cameraInput: InputStream? = null
    private var cameraExpiry: Job? = null
    private var pendingDraftLocation by mutableStateOf<PendingDraftLocation?>(null)

    private class PendingDraftLocation(
        val binding: OwnerSettingsSession,
        val route: KladdeRoute,
        val granted: Boolean,
    )

    private sealed interface DraftPhotoInput {
        class Library(
            val uris: List<Uri>,
        ) : DraftPhotoInput

        class Camera(
            val stream: InputStream,
        ) : DraftPhotoInput
    }

    private class PickedDraftPhotos(
        val binding: OwnerSettingsSession,
        val route: KladdeRoute,
        val request: PhotoRequest,
        val input: DraftPhotoInput,
    ) {
        fun dispose() {
            request.cancel()
            (input as? DraftPhotoInput.Camera)?.stream?.let(::closeCameraInput)
        }
    }

    private class DraftCameraConsent(
        val binding: OwnerSettingsSession,
        val route: KladdeRoute,
        val draft: DraftId,
    )

    private lateinit var pickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var cameraLauncher: ActivityResultLauncher<Intent>
    private lateinit var locationPermissionLauncher: ActivityResultLauncher<Array<String>>
    private val securitySettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            lifecycleScope.launch { vaultController.initialize() }
        }
    private val platformSources by lazy { AndroidSourceAccess(applicationContext) }
    private var sourceAccessFailed by mutableStateOf(false)
    private var accessChange: Pair<SourceConsentGate, SourceConsentGate.AccessChange>? = null
    private var microphonePending = false
    private var voiceNotice by mutableStateOf<Int?>(null)
    private var interruptedVoiceVault by mutableStateOf<VaultSession?>(null)
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            endPermissionFlow()
            microphonePending = false
            voiceNotice = if (granted) R.string.voice_microphone_ready else R.string.voice_microphone_denied
        }

    private val sourcePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            endPermissionFlow()
            finishSourceAccessChange()
        }
    private val sourceSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            endPermissionFlow()
            finishSourceAccessChange()
        }
    private var remindersAllowed by mutableStateOf(false)
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            endPermissionFlow()
            remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)
            ReminderScheduler.rescheduleAll(this)
        }
    private val reminderSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            endPermissionFlow()
            remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)
            ReminderScheduler.rescheduleAll(this)
        }
    private var activeShareUri: Uri? = null
    private val shareLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            SharedPhotoProvider.revoke(this, activeShareUri)
            activeShareUri = null
        }
    private val deviceLockEvents =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        suppressAutoUnlock = false
                        pendingPermissionFlows = 0
                        accessChange = null
                        restoringReplacement?.cancel()
                        closePublicRestore()
                        clearCameraHandoff()
                        suspendPresentation()
                        queueVaultTransition(vaultController::onScreenLocked)
                    }

                    Intent.ACTION_USER_PRESENT -> {
                        recheckDeviceUnlock()
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sweepDetachedRestore(this)
        lifecycleScope.launch(Dispatchers.IO) { DraftCameraOutput.cleanAbandoned(applicationContext) }
        setRecentsScreenshotEnabled(false)
        window.addFlags(FLAG_SECURE)
        enableEdgeToEdge()
        ReminderScheduler.clearDeliveredNotifications(this)
        remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)

        navigation = KladdeNavigationState(savedInstanceState?.getString(SAVED_NAVIGATION))
        if (savedInstanceState == null) receive(intent)
        setIntent(Intent(this, MainActivity::class.java))
        val vaultMetadata = FileVaultMetadataStore(File(noBackupFilesDir, "vault/metadata.json"))
        val wrapping = AndroidKeystoreKeyWrapper()
        restoreCoordinator =
            AndroidRestoreCoordinator(
                applicationContext,
                wrapping,
                vaultMetadata,
                { vaultController },
                { ownerSettings.get()?.let { it.vault to it.database } },
            )
        vaultController =
            VaultController(
                metadataStore = vaultMetadata,
                keyWrapper = wrapping,
                credentialStatusProvider = { AndroidDeviceCredential.status(this) },
                afterAuthenticatedExistingSelection = {
                    var counts: RestorePreview? = null
                    val result = restoreCoordinator.verifyAfterDeviceAuthentication { counts = it }
                    verifiedRestoreCounts = counts.takeIf { result == GenerationRecovery.RESTORED }
                    restoreNotice = result
                    result != GenerationRecovery.NEEDS_RECOVERY
                },
                openGeneration = { session, mode ->
                    val database = KladdeDatabaseFactory.openForSession(applicationContext, session, mode)
                    val repository = SettingsRepository(database)
                    val snapshot = repository.snapshot()
                    val sourceConsent =
                        SourceConsentGate.open(VaultSourceConsentStore(database, session)) { source ->
                            if (session.isOpen) platformSources.check(source) else SourceAccess.UNAVAILABLE
                        }
                    session.registerResource(sourceConsent)
                    val inlineRepliesEnabled = database.preferenceDao().get(ReminderInlineCapture.PREF_KEY) == "1"
                    val binding =
                        OwnerSettingsSession(
                            session,
                            database,
                            repository,
                            snapshot,
                            sourceConsent = sourceConsent,
                            calendarSelections = openCalendarSelections(database.preferenceDao(), sourceConsent),
                            context = applicationContext,
                            initialInlineRepliesEnabled = inlineRepliesEnabled,
                        )
                    ownerSettings.set(binding)
                    session.scope.launch {
                        try {
                            binding.reminders.syncCurrent()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // A reminder scheduling failure must not block access to the journal.
                        }
                    }
                    val visitsEnabled = sourceConsent.status(JournalSource.VISITS).enabled
                    if (!inlineRepliesEnabled) {
                        InlineReplyGrantMirror.credentialProtected(applicationContext)?.clear()
                    }
                    if (visitsEnabled || inlineRepliesEnabled) {
                        session.scope.launch {
                            try {
                                AndroidCaptureInboxHost.attachOnUnlock(
                                    applicationContext,
                                    database,
                                    session,
                                    if (visitsEnabled) binding.visits else null,
                                    if (inlineRepliesEnabled) binding.inlineReplies else null,
                                )
                                if (inlineRepliesEnabled) {
                                    val mirrored = InlineReplyGrantMirror.credentialProtected(applicationContext)?.load()
                                    if (mirrored == null ||
                                        mirrored.generation != session.generationId ||
                                        !AndroidCaptureInboxHost.isAdmitted(applicationContext, mirrored)
                                    ) {
                                        InlineReplyGrantMirror.credentialProtected(applicationContext)?.clear()
                                        database.preferenceDao().put(
                                            com.kladde.app.database
                                                .VaultPreferenceEntity(ReminderInlineCapture.PREF_KEY, "0"),
                                        )
                                        binding.inlineRepliesEnabled.value = false
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                if (visitsEnabled) {
                                    binding.visitStatus.value = VisitCollectionStatus.SINK_UNAVAILABLE
                                }
                            }
                        }
                    }
                    session.registerResource(
                        Closeable {
                            ownerSettings.compareAndSet(binding, null)
                            pendingPersonPhoto = null
                            pendingComposerLaunch = null
                        },
                    )
                    vaultController.setLockTimeout(snapshot.security.resolvedLockTimeout())
                },
            )
        CoroutineScope(Dispatchers.Main.immediate).launch {
            for (event in vaultEvents) event()
        }

        // Register across STOP so raw results go to the in-memory gate, never saved route state.
        pickerLauncher =
            activityResultRegistry.register(PICKER_KEY, ActivityResultContracts.StartActivityForResult()) { result ->
                externalPicker.receive(result)
                refreshNavigation()
            }
        cameraLauncher =
            activityResultRegistry.register(
                CAMERA_KEY,
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val output = cameraOutput
                cameraOutput = null
                if (output != null) {
                    cameraInput = output.takeImage(result.resultCode == RESULT_OK)
                    if (cameraInput != null) {
                        cameraExpiry =
                            lifecycleScope.launch {
                                delay(3 * 60 * 1000L)
                                clearCameraHandoff()
                            }
                    } else if (result.resultCode == RESULT_OK) {
                        Toast.makeText(this, R.string.photo_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
                cameraResult.receive(Unit)
                if (output != null && cameraInput == null) clearCameraHandoff()
                refreshNavigation()
            }
        locationPermissionLauncher =
            activityResultRegistry.register(
                LOCATION_PERMISSION_KEY,
                ActivityResultContracts.RequestMultiplePermissions(),
            ) { grants ->
                endPermissionFlow()
                locationPermissionGate.receive(grants)
                refreshNavigation()
            }
        ContextCompat.registerReceiver(
            this,
            deviceLockEvents,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        content =
            ComposeView(this).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                setContent {
                    val state by vaultController.state.collectAsState()
                    val covered by vaultController.curtainVisible.collectAsState()
                    val visible by navigation.visible.collectAsState()
                    val present = initialized && foregroundReady
                    val privateRoute = visible.route.takeIf { canShowPrivate(state, covered) }
                    val binding =
                        (state as? VaultState.Open)?.let { open ->
                            ownerSettings.get()?.takeIf { it.vault === open.session }
                        }
                    val homeRevision by navigation.homeRevision.collectAsState()
                    val feedPosition = remember(binding, homeRevision) { FeedPosition() }
                    val profileScroll = remember(binding) { ScrollState(0) }
                    val statisticsPosition = remember(binding) { StatisticsPosition() }
                    val tagNavigation = remember(binding) { AlbumTagNavigationState() }
                    val mapCameras = remember(binding) { MapCameraStore() }
                    val mapTiles = remember(binding) { binding?.let { MapTileSession(it.sourceConsent) } }
                    DisposableEffect(mapTiles) { onDispose { mapTiles?.close() } }
                    val data = binding?.state?.collectAsState()?.value
                    val settings = data?.settings
                    val restoring = present && publicRestore && (state is VaultState.New || state is VaultState.RecoveryRequired)
                    val dark =
                        when (settings?.portable?.resolvedThemeMode()) {
                            AppThemeMode.LIGHT -> false
                            AppThemeMode.DARK -> true
                            else -> isSystemInDarkTheme()
                        }
                    BackHandler(enabled = present && (restoring || (visible.canGoBack && settings?.needsIdentity == false))) {
                        if (restoring) closePublicRestore() else navigation.back()
                    }
                    val privateVisible = privateRoute != null && settings != null
                    LaunchedEffect(binding, privateRoute) {
                        if (!publicRestore && privateRoute != KladdeRoute.Restore) restoreDocument = null
                        val result = pickedDraftPhotos
                        if (result != null && !isCurrentEntryRoute(result.binding, result.route)) clearPickedDraftPhotos()
                        val camera = draftCamera
                        if (camera != null && !isCurrentEntryRoute(camera.binding, camera.route)) draftCamera = null
                        val location = pendingDraftLocation
                        if (location != null && !isCurrentEntryRoute(location.binding, location.route)) pendingDraftLocation = null
                    }
                    val language = settings?.portable?.resolvedLanguage()?.takeIf { privateVisible }
                    LaunchedEffect(binding, language) {
                        if (language != null && ownerSettings.get() === binding && canShowPrivate()) applyLanguage(language)
                    }
                    val allowJournalScreenshots =
                        data?.saving == false && settings?.needsIdentity == false &&
                            !settings.security.screenshotBlockingEnabled
                    val block = privateRoute.blocksScreenshots(allowJournalScreenshots)
                    LaunchedEffect(present, privateVisible, block, dark) {
                        presentWindow(present, privateVisible, block)
                        WindowCompat.getInsetsController(window, window.decorView).apply {
                            isAppearanceLightStatusBars = !dark
                            isAppearanceLightNavigationBars = !dark
                        }
                    }
                    LaunchedEffect(present, windowFocused, state, presentationFailed, suppressAutoUnlock) {
                        when {
                            state is VaultState.Open -> {
                                suppressAutoUnlock = false
                            }

                            present && windowFocused && !presentationFailed &&
                                state is VaultState.Locked && !suppressAutoUnlock -> {
                                suppressAutoUnlock = true
                                authenticate(create = false)
                            }
                        }
                    }
                    KladdeTheme(darkTheme = dark) {
                        CompositionLocalProvider(LocalTactile provides (settings?.portable?.hapticsEnabled ?: true)) {
                            KladdeGuardHost(
                                vaultState = state,
                                present = present,
                                privateRoute = privateRoute.takeIf { privateVisible },
                                presentationFailed = presentationFailed,
                                onStart = { authenticate(create = true) },
                                onUnlock = { authenticate(create = false) },
                                onRetry = ::retry,
                                onSecuritySettings = ::openDeviceSecurity,
                                showRestore = restoring,
                                onOpenRestore = { publicRestore = true },
                                onCloseRestore = ::closePublicRestore,
                                restoreDestination = { PublicRestoreDestination() },
                                privateDestination = { route ->
                                    if (binding != null && data != null) {
                                        PrivateDestination(
                                            route,
                                            binding,
                                            data,
                                            feedPosition,
                                            profileScroll,
                                            tagNavigation,
                                            statisticsPosition,
                                            mapCameras,
                                            mapTiles,
                                        )
                                    }
                                },
                            )
                            if (privateVisible) {
                                restoreCompletion?.let { counts ->
                                    RestoreCompletionDialog(counts) { restoreCompletion = null }
                                }
                            }
                        }
                    }
                }
            }
        curtain =
            View(this).apply {
                val dark =
                    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                        Configuration.UI_MODE_NIGHT_YES
                setBackgroundColor((if (dark) KladdeDarkColors else KladdeLightColors).canvas.toArgb())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = true
            }
        setContentView(
            FrameLayout(this).apply {
                addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(curtain, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            },
        )

        lifecycleScope.launch {
            vaultController.initialize()
            initialized = true
            refreshNavigation()
        }
        lifecycleScope.launch {
            combine(vaultController.state, vaultController.curtainVisible) { _, _ -> Unit }
                .collect { refreshNavigation() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        suppressAutoUnlock = false
        clearCameraHandoff()
        receive(intent)
        setIntent(Intent(this, MainActivity::class.java))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(SAVED_NAVIGATION, navigation.save())
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        if (authJob?.isActive != true) suppressAutoUnlock = false
        suspendPresentation()
        val minimumGraceMs = if (pendingPermissionFlows > 0) PERMISSION_FLOW_GRACE_MS else 0L
        queueVaultTransition({ vaultController.onAppBackgrounded(minimumGraceMs) })
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        ReminderScheduler.clearDeliveredNotifications(this)
        remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)
        ReminderScheduler.rescheduleAll(this)
        val deviceLocked = getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false
        if (!deviceLocked && foregroundReady && !presentationFailed) {
            ownerSettings.get()?.sourceConsent?.refresh()
            refreshNavigation()
        } else {
            resumePresentation()
        }
        pendingPermissionFlows = 0
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        if (hasFocus) recheckDeviceUnlock()
    }

    override fun onDestroy() {
        authJob?.cancel()
        pendingPermissionFlows = 0
        finishSourceAccessChange()
        SharedPhotoProvider.revokeAll(this)
        activeShareUri = null
        externalPicker.clear()
        pickedReadableExport = null
        createdBackupDocument = null
        closePublicRestore()
        clearCameraHandoff()
        locationPermissionGate.clear()
        clearPickedDraftPhotos()
        pickerLauncher.unregister()
        cameraLauncher.unregister()
        locationPermissionLauncher.unregister()
        unregisterReceiver(deviceLockEvents)
        concealWindow()
        queueVaultTransition(vaultController::lock)
        vaultEvents.close()
        super.onDestroy()
    }

    internal fun openPrivatePicker(
        intent: Intent,
        accept: (ActivityResult) -> Unit,
    ): Boolean {
        if (!canShowPrivate() || !externalPicker.begin(accept)) return false
        lockNow()
        return try {
            pickerLauncher.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            externalPicker.launchFailed()
            false
        } catch (_: SecurityException) {
            externalPicker.launchFailed()
            false
        }
    }

    private fun chooseReadableExport(scope: ExportApproval): Boolean {
        val active = ownerSettings.get() ?: return false
        if (!isCurrentEntryRoute(active, KladdeRoute.Export)) return false
        val generation = active.vault.generationId
        val contract = ReadableExportDocuments.createDocument
        val intent = contract.createIntent(this, ReadableExportDocuments.suggestedName(scope))
        return openPrivatePicker(intent) { result ->
            val current = ownerSettings.get() ?: return@openPrivatePicker
            if (current.vault.generationId != generation || !isCurrentEntryRoute(current, KladdeRoute.Export)) {
                return@openPrivatePicker
            }
            pickedReadableExport = PickedReadableExport(generation, scope, contract.parseResult(result.resultCode, result.data))
        }
    }

    private fun receive(incoming: Intent) {
        val id = runCatching { incoming.getStringExtra(EXTRA_TARGET_ID) }.getOrNull()
        RouteSanitizer.fromExternalAction(incoming.action, id)?.let(navigation::receive)
    }

    private fun authenticate(create: Boolean) {
        if (!foregroundReady || presentationFailed || authJob?.isActive == true || restoringReplacement?.isActive == true) return
        if (!create) suppressAutoUnlock = true
        authJob =
            lifecycleScope.launch {
                val prompt =
                    suspend {
                        val result =
                            AndroidDeviceCredential.authenticate(
                                activity = this@MainActivity,
                                title = getString(R.string.app_name),
                                subtitle = getString(R.string.action_unlock),
                            )
                        lifecycle.withResumed {
                            if (result == AuthResult.Cancelled) navigation.cancelPendingCapture()
                            result
                        }
                    }
                val reopened = if (create) vaultController.createVault(prompt) else vaultController.unlock(prompt)
                if (reopened !is VaultState.Open) clearCameraHandoff()
                when (restoreNotice) {
                    GenerationRecovery.RESTORED -> {
                        if (reopened is VaultState.Open) {
                            navigation.resetAfterRestore()
                            restoreCompletion = verifiedRestoreCounts
                        }
                    }

                    GenerationRecovery.ROLLED_BACK -> {
                        navigation.resetAfterRestore()
                        val message =
                            if (reopened == VaultState.New) {
                                R.string.restore_install_rolled_back_new
                            } else {
                                R.string.restore_install_rolled_back
                            }
                        Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                    }

                    else -> {
                        Unit
                    }
                }
                restoreNotice = null
                verifiedRestoreCounts = null
            }
    }

    private fun retry() {
        if (presentationFailed) {
            resumePresentation()
        } else {
            val recovery = vaultController.state.value as? VaultState.RecoveryRequired ?: return
            authenticate(create = recovery.generationId == null)
        }
    }

    private fun openDeviceSecurity() {
        try {
            securitySettings.launch(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            return
        }
    }

    private fun canShowPrivate(
        state: VaultState = vaultController.state.value,
        covered: Boolean = vaultController.curtainVisible.value,
    ): Boolean =
        initialized && foregroundReady && !presentationFailed && !covered &&
            state is VaultState.Open && state.session.isOpen

    private fun refreshNavigation() {
        val visible = canShowPrivate()
        if (!visible && windowShowsPrivate) concealWindow()
        navigation.setPrivateVisible(visible)
        ownerSettings.get()?.sourceConsent?.setForeground(visible)
        externalPicker.completeIfVisible(visible)
        cameraResult.completeIfVisible(visible)
        locationPermissionGate.completeIfVisible(visible)
        finishPublicRestoreSelection()
    }

    private fun suspendPresentation(): Int {
        restoreCompletion = null
        restoreDocument = null
        pickedReadableExport = null
        createdBackupDocument = null
        val binding = ownerSettings.get()
        foregroundReady = false
        concealWindow()
        navigation.setPrivateVisible(false)
        binding?.voiceNotes?.endPresentation()
        binding?.sourceConsent?.setForeground(false)
        if (binding?.voiceCapture?.interrupt() == true) interruptedVoiceVault = binding.vault
        clearPickedDraftPhotos()
        draftCamera = null
        pendingDraftLocation = null
        return ++presentationTicket
    }

    private fun recheckDeviceUnlock() {
        if (!foregroundReady && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            resumePresentation(onlyIfDeviceUnlocked = true)
        }
    }

    private fun resumePresentation(onlyIfDeviceUnlocked: Boolean = false) {
        val locked = getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false
        if (onlyIfDeviceUnlocked && (locked || pendingUnlockedPresentation == presentationTicket)) return
        val ticket = suspendPresentation()
        if (!locked) pendingUnlockedPresentation = ticket
        queueVaultTransition({ vaultController.onAppForegrounded(locked) }) { success ->
            if (ticket == presentationTicket && !locked && !isDestroyed) {
                pendingUnlockedPresentation = null
                foregroundReady = true
                presentationFailed = !success
                refreshNavigation()
            }
        }
    }

    private fun lockNow(preserveCameraHandoff: Boolean = false) {
        pendingPermissionFlows = 0
        accessChange = null
        suppressAutoUnlock = true
        if (!preserveCameraHandoff) clearCameraHandoff()
        val ticket = suspendPresentation()
        queueVaultTransition(vaultController::lock) { success ->
            if (ticket == presentationTicket && !isDestroyed) {
                foregroundReady = true
                presentationFailed = !success
                refreshNavigation()
            }
        }
    }

    private fun queueVaultTransition(
        work: () -> Unit,
        complete: (Boolean) -> Unit = {},
    ) {
        check(
            vaultEvents
                .trySend {
                    val success =
                        try {
                            work()
                            true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    complete(success)
                }.isSuccess,
        )
    }

    private inline fun launchPermissionFlow(launch: () -> Unit) {
        pendingPermissionFlows++
        try {
            launch()
        } catch (t: Throwable) {
            endPermissionFlow()
            throw t
        }
    }

    private fun endPermissionFlow() {
        if (pendingPermissionFlows > 0) pendingPermissionFlows--
    }

    private fun concealWindow() {
        revealOnDraw?.removeListener()
        revealOnDraw = null
        window.addFlags(FLAG_SECURE)
        curtain.visibility = View.VISIBLE
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        window.insetsController?.hide(WindowInsets.Type.ime())
        windowShowsPrivate = false
    }

    private fun presentWindow(
        present: Boolean,
        showingPrivate: Boolean,
        blockScreenshots: Boolean,
    ) {
        if (!present) return
        if (!showingPrivate || blockScreenshots) window.addFlags(FLAG_SECURE)
        revealOnDraw?.removeListener()
        revealOnDraw =
            content.doOnPreDraw {
                revealOnDraw = null
                if (!foregroundReady || (showingPrivate && !canShowPrivate())) return@doOnPreDraw
                if (showingPrivate && !blockScreenshots) window.clearFlags(FLAG_SECURE)
                windowShowsPrivate = showingPrivate
                curtain.visibility = View.GONE
                content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
    }

    private fun applyLanguage(language: AppLanguage) {
        val manager = getSystemService(LocaleManager::class.java) ?: return
        val tags = language.platformLocaleUpdate(manager.applicationLocales.toLanguageTags()) ?: return
        manager.applicationLocales = LocaleList.forLanguageTags(tags)
    }

    private fun editSettings(
        failure: Int = R.string.settings_save_failed,
        afterSaving: (OwnerSettingsSession) -> Unit = {},
        edit: suspend (OwnerSettingsSession) -> Unit,
    ) {
        val binding = ownerSettings.get() ?: return
        val before = binding.state.value
        if (!canShowPrivate() || before.saving) return
        binding.state.value = before.copy(saving = true, error = null)
        binding.vault.scope.launch {
            try {
                edit(binding)
                val updated = binding.repository.snapshot()
                withContext(Dispatchers.Main.immediate) {
                    if (ownerSettings.get() !== binding) return@withContext
                    vaultController.setLockTimeout(updated.security.resolvedLockTimeout())
                    binding.state.value = OwnerSettingsState(updated)
                    if (canShowPrivate()) afterSaving(binding)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                binding.state.value = before.copy(error = failure)
            }
        }
    }

    private fun visitActions(binding: OwnerSettingsSession) =
        AndroidVisitOwnerActions(
            applicationContext,
            binding.database,
            binding.vault,
            binding.sourceConsent,
            binding.visits,
        ) {
            ownerSettings.get() === binding && binding.vault.isOpen &&
                binding.sourceConsent.status(JournalSource.VISITS).access != SourceAccess.DISABLED
        }

    private fun startVisits() =
        editSettings(failure = R.string.visit_status_unavailable) { binding ->
            binding.visitStatus.value = visitActions(binding).startAfterOwnerOptIn()
        }

    private fun clearSavedVisits() =
        editSettings(failure = R.string.visit_status_unavailable) {
            it.visits.clearConfirmedVisits()
        }

    private fun changeSource(
        source: JournalSource,
        enabled: Boolean,
    ) {
        editSettings(
            failure = if (source == JournalSource.VISITS) R.string.visit_status_unavailable else R.string.settings_save_failed,
            afterSaving = { binding ->
                if (enabled && binding.sourceConsent.status(source).access == SourceAccess.UNAVAILABLE) {
                    requestSourcePermissions(source)
                }
            },
        ) { binding ->
            if (source != JournalSource.VISITS) {
                binding.sourceConsent.setEnabled(source, enabled)
            } else if (enabled) {
                // Explicit opt-in is not a Start action. Clear any failed prior retirement before re-enabling.
                check(AndroidCaptureInboxHost.stopVisits(applicationContext, binding.vault))
                check(binding.sourceConsent.setEnabled(source, true))
                binding.visitStatus.value = VisitCollectionStatus.OFF
            } else {
                val stopped =
                    try {
                        visitActions(binding).stopFromOwner()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                val disabled = binding.sourceConsent.setEnabled(source, false)
                binding.visitStatus.value =
                    if (stopped && disabled) {
                        VisitCollectionStatus.OFF
                    } else {
                        VisitCollectionStatus.SINK_UNAVAILABLE
                    }
                check(stopped && disabled)
            }
        }
    }

    private fun requestSourcePermissions(source: JournalSource) {
        val permissions = platformSources.requestablePermissions(source)
        if (permissions.isEmpty()) return
        launchSourceAccessChange(source) { sourcePermissions.launch(permissions) }
    }

    private fun openSourceSettings(source: JournalSource) {
        launchSourceAccessChange(source) {
            try {
                sourceSettings.launch(platformSources.settingsIntent(source))
            } catch (_: ActivityNotFoundException) {
                sourceSettings.launch(platformSources.appSettingsIntent())
            } catch (_: SecurityException) {
                sourceSettings.launch(platformSources.appSettingsIntent())
            }
        }
    }

    private fun launchSourceAccessChange(
        source: JournalSource,
        launch: () -> Unit,
    ) {
        val binding = ownerSettings.get() ?: return
        val gate = binding.sourceConsent
        if (accessChange?.first !== gate) accessChange = null
        if (!canShowPrivate() || navigation.visible.value.route != KladdeRoute.SourcesSettings || accessChange != null) return
        val change = gate.beginAccessChange(source) ?: return
        sourceAccessFailed = false
        accessChange = gate to change
        try {
            launchPermissionFlow(launch)
        } catch (_: ActivityNotFoundException) {
            finishSourceAccessChange()
            sourceAccessFailed = true
        } catch (_: SecurityException) {
            finishSourceAccessChange()
            sourceAccessFailed = true
        }
    }

    private fun finishSourceAccessChange() {
        val (gate, change) = accessChange ?: return
        accessChange = null
        gate.finishAccessChange(change)
    }

    private fun chooseOwnerPhoto(name: String) {
        val defaultName = getString(R.string.label_me)
        editSettings(
            failure = R.string.settings_photo_failed,
            afterSaving = { binding ->
                photoPickerUnavailable = false
                val generation = binding.vault.generationId
                val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                val launched =
                    openPrivatePicker(picker) { result ->
                        val uri = result.data?.data
                        val current = ownerSettings.get()
                        if (result.resultCode == RESULT_OK && uri != null && current != null &&
                            current.vault.generationId == generation && current.state.value.settings.needsIdentity
                        ) {
                            editSettings(failure = R.string.settings_photo_failed) { active ->
                                active.database.media.importOwnerPhoto(contentResolver, uri)
                            }
                        }
                    }
                if (!launched) photoPickerUnavailable = true
            },
        ) { it.repository.saveIdentityDraft(name, defaultName) }
    }

    private fun startVoice(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
        controller: ComposerController,
    ) {
        if (!isCurrentEntryRoute(binding, route) || microphonePending) return
        voiceNotice = null
        interruptedVoiceVault = null
        if (AndroidVoiceRecorder.hasPermission(this)) {
            controller.prepareVoice { draft ->
                if (isCurrentEntryRoute(binding, route)) binding.voiceCapture.start(draft)
            }
        } else {
            microphonePending = true
            try {
                launchPermissionFlow { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) }
            } catch (_: IllegalStateException) {
                microphonePending = false
                voiceNotice = R.string.voice_microphone_denied
            }
        }
    }

    private fun chooseDraftPhotos(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
        draftId: DraftId,
    ): Boolean {
        if (pickedDraftPhotos != null || !isCurrentEntryRoute(binding, route)) return false
        val generation = binding.vault.generationId
        val placeholder =
            (route == KladdeRoute.Home || route == KladdeRoute.Composer) &&
                binding.newComposer.isNewPhotoPlaceholder(draftId)
        val request = PhotoIntake(binding.database, binding.vault).begin(draftId, PhotoSource.PICKER) ?: return false
        val launched =
            openPrivatePicker(PhotoPicker.intent()) { result ->
                val active = ownerSettings.get()
                if (active == null || active.vault.generationId != generation || !isCurrentEntryRoute(active, route)) {
                    request.cancel()
                    return@openPrivatePicker
                }
                val selected = PhotoPicker.selected(result.resultCode, result.data)
                if (selected.isEmpty()) {
                    request.cancel()
                    if (placeholder) active.newComposer.cancelPhotoPlaceholder(draftId)
                } else {
                    pickedDraftPhotos = PickedDraftPhotos(active, route, request, DraftPhotoInput.Library(selected))
                }
            }
        if (!launched) request.cancel()
        return launched
    }

    private fun clearPickedDraftPhotos() {
        pickedDraftPhotos?.dispose()
        pickedDraftPhotos = null
    }

    private fun openDraftCamera(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
        draftId: DraftId,
    ): Boolean {
        if (draftCamera != null || cameraOutput != null || cameraInput != null ||
            !isCurrentEntryRoute(binding, route)
        ) {
            return false
        }
        draftCamera = DraftCameraConsent(binding, route, draftId)
        return true
    }

    private fun launchDraftCamera(active: DraftCameraConsent) {
        if (draftCamera !== active || !isCurrentEntryRoute(active.binding, active.route)) return
        draftCamera = null
        val generation = active.binding.vault.generationId
        val route = active.route
        val draft = active.draft
        val output =
            try {
                DraftCameraOutput.create(this)
            } catch (_: IOException) {
                Toast.makeText(this, R.string.photo_camera_error, Toast.LENGTH_SHORT).show()
                return
            }
        if (!cameraResult.begin {
                val input = cameraInput
                cameraInput = null
                cameraExpiry?.cancel()
                cameraExpiry = null
                val binding = ownerSettings.get()
                val request =
                    if (binding != null && binding.vault.generationId == generation &&
                        isCurrentEntryRoute(binding, route) && pickedDraftPhotos == null
                    ) {
                        PhotoIntake(binding.database, binding.vault).begin(draft, PhotoSource.CAMERA)
                    } else {
                        null
                    }
                if (input != null && binding != null && request != null) {
                    pickedDraftPhotos = PickedDraftPhotos(binding, route, request, DraftPhotoInput.Camera(input))
                } else {
                    input?.let(::closeCameraInput)
                }
            }
        ) {
            output.discard()
            return
        }
        cameraOutput = output
        // Cover and lock the journal just as for the library picker. The camera receives
        // only its empty output file; the resulting bytes are not read before re-authentication.
        lockNow(preserveCameraHandoff = true)
        try {
            cameraLauncher.launch(output.intent())
        } catch (_: ActivityNotFoundException) {
            cameraLaunchFailed()
        } catch (_: SecurityException) {
            cameraLaunchFailed()
        }
    }

    private fun cameraLaunchFailed() {
        cameraResult.launchFailed()
        clearCameraHandoff()
        Toast.makeText(this, R.string.photo_camera_error, Toast.LENGTH_LONG).show()
    }

    private fun clearCameraHandoff() {
        draftCamera = null
        cameraResult.clear()
        cameraOutput?.discard()
        cameraOutput = null
        cameraInput?.let(::closeCameraInput)
        cameraInput = null
        cameraExpiry?.cancel()
        cameraExpiry = null
        if (pickedDraftPhotos?.input is DraftPhotoInput.Camera) clearPickedDraftPhotos()
    }

    private suspend fun requestDraftLocation(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
    ): CurrentLocationResult {
        if (pendingDraftLocation != null || !isCurrentEntryRoute(binding, route)) return CurrentLocationResult.Failed
        if (CurrentLocationAccess.hasForegroundPermission(this)) {
            return CurrentLocationAccess.readCurrent(this)
        }
        val generation = binding.vault.generationId
        val accepted =
            locationPermissionGate.begin { grants ->
                val current = ownerSettings.get()
                if (current == null || current.vault.generationId != generation || !isCurrentEntryRoute(current, route)) {
                    return@begin
                }
                val granted =
                    grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                        grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
                        CurrentLocationAccess.hasForegroundPermission(this)
                pendingDraftLocation = PendingDraftLocation(current, route, granted)
            }
        if (!accepted) return CurrentLocationResult.Failed
        try {
            launchPermissionFlow {
                locationPermissionLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            }
        } catch (_: ActivityNotFoundException) {
            locationPermissionGate.launchFailed()
            return CurrentLocationResult.Failed
        } catch (_: SecurityException) {
            locationPermissionGate.launchFailed()
            return CurrentLocationResult.PermissionDenied
        }
        return CurrentLocationResult.PermissionRequested
    }

    @Composable
    private fun DeliverDraftLocation(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
        controller: ComposerController,
    ) {
        val pending = pendingDraftLocation?.takeIf { it.binding === binding && it.route == route } ?: return
        LaunchedEffect(pending, controller) {
            try {
                val ready = controller.state.first { it.work == null }
                if (!ready.editable || pendingDraftLocation !== pending || !isCurrentEntryRoute(binding, route)) {
                    return@LaunchedEffect
                }
                val result =
                    if (pending.granted) {
                        CurrentLocationAccess.readCurrent(this@MainActivity)
                    } else {
                        CurrentLocationResult.PermissionDenied
                    }
                val current = controller.state.value
                if (!isCurrentEntryRoute(binding, route) || !current.editable || current.payload !== ready.payload) {
                    return@LaunchedEffect
                }
                when (result) {
                    is CurrentLocationResult.Found -> {
                        controller.applyManualPlace(result.place)
                    }

                    CurrentLocationResult.PermissionDenied -> {
                        controller.showPlaceWithNotice(R.string.placement_location_denied)
                    }

                    CurrentLocationResult.PermissionRequested -> {
                        Unit
                    }

                    CurrentLocationResult.ProviderUnavailable,
                    CurrentLocationResult.Failed,
                    -> {
                        controller.showPlaceWithNotice(R.string.placement_location_unavailable)
                    }
                }
            } finally {
                if (pendingDraftLocation === pending) pendingDraftLocation = null
            }
        }
    }

    @Composable
    private fun DeliverDraftPhotos(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
        controller: ComposerController,
        autoUsePhotoTimestamp: Boolean,
    ) {
        val result = pickedDraftPhotos?.takeIf { it.binding === binding && it.route == route }
        val routeScope = rememberCoroutineScope()
        LaunchedEffect(result, controller) {
            if (result == null || pickedDraftPhotos !== result || !isCurrentEntryRoute(binding, route)) return@LaunchedEffect
            pickedDraftPhotos = null
            val extracted = AtomicReference<PhotoMetadata?>(null)
            val import =
                controller.finishPicker(
                    result.request.draftId,
                    autoUsePhotoTimestamp = autoUsePhotoTimestamp,
                    extractedMetadata = extracted::get,
                ) {
                    val batch =
                        routeScope.async {
                            if (!isCurrentEntryRoute(binding, route)) throw CancellationException("Photo editor is no longer current")
                            try {
                                val intake = PhotoIntake(binding.database, binding.vault)
                                val zone = controller.photoMetadataZone()
                                val onMetadata: (PhotoMetadata) -> Unit = { metadata ->
                                    extracted.updateAndGet { existing -> mergePhotoMetadata(existing, metadata) }
                                }
                                val items =
                                    when (val input = result.input) {
                                        is DraftPhotoInput.Library -> {
                                            intake.attachSelected(result.request, contentResolver, input.uris, zone, onMetadata)
                                        }

                                        is DraftPhotoInput.Camera -> {
                                            listOf(
                                                intake.attachCamera(result.request, input.stream, zone, onMetadata)
                                                    ?: throw CancellationException("Camera selection is no longer active"),
                                            )
                                        }
                                    }
                                Result.success(items)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                Result.failure(failure)
                            }
                        }
                    try {
                        val outcomes = batch.await().getOrThrow()
                        if (!routeScope.isActive || !isCurrentEntryRoute(binding, route)) {
                            throw CancellationException("Photo editor is no longer current")
                        }
                        outcomes
                    } finally {
                        batch.cancel()
                    }
                }
            import.invokeOnCompletion { result.dispose() }
        }
    }

    @Composable
    private fun RenderDraftCamera(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
    ) {
        val active = draftCamera?.takeIf { it.binding === binding && it.route == route } ?: return
        CameraConsentDialog(
            onOpenCamera = { launchDraftCamera(active) },
            onUseLibrary = {
                draftCamera = null
                chooseDraftPhotos(binding, route, active.draft)
            },
            onDismiss = { draftCamera = null },
        )
    }

    private fun openPersonPhotoPicker(personId: String) {
        val binding = ownerSettings.get() ?: return
        val route = KladdeRoute.PersonDetail(personId)
        if (!isCurrentEntryRoute(binding, route)) return
        val generation = binding.vault.generationId
        val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        val launched =
            openPrivatePicker(picker) { result ->
                val uri = result.data?.data
                val current = ownerSettings.get()
                if (result.resultCode == RESULT_OK && uri != null && current != null &&
                    current.vault.generationId == generation && isCurrentEntryRoute(current, route)
                ) {
                    current.vault.scope.launch {
                        try {
                            val bitmap = decodeAvatarSource(contentResolver, uri)
                            withContext(Dispatchers.Main.immediate) {
                                if (isCurrentEntryRoute(current, route)) {
                                    pendingPersonPhoto = PendingAvatarCrop(personId, bitmap)
                                } else {
                                    bitmap.recycle()
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            withContext(Dispatchers.Main.immediate) {
                                if (isCurrentEntryRoute(current, route)) {
                                    Toast.makeText(this@MainActivity, R.string.people_error_photo, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
        if (!launched) Toast.makeText(this, R.string.people_error_photo, Toast.LENGTH_SHORT).show()
    }

    @Composable
    private fun PrivateDestination(
        route: KladdeRoute,
        binding: OwnerSettingsSession,
        data: OwnerSettingsState,
        feedPosition: FeedPosition,
        profileScroll: ScrollState,
        tagNavigation: AlbumTagNavigationState,
        statisticsPosition: StatisticsPosition,
        mapCameras: MapCameraStore,
        mapTiles: MapTileSession?,
    ) {
        val config = data.settings
        val owner = config.owner
        val defaultName = stringResource(R.string.label_me)
        if (config.needsIdentity || owner == null) {
            val avatar by ownerAvatar(binding.database.media, owner?.avatarId)
            OwnerIdentitySetupScreen(
                owner,
                avatar,
                data.saving,
                data.error ?: R.string.settings_photo_failed.takeIf { photoPickerUnavailable },
                onComplete = { name -> editSettings { it.repository.completeOnboarding(name, defaultName) } },
                onChoosePhoto = ::chooseOwnerPhoto,
                onRemovePhoto = {
                    owner?.avatarId?.let { id ->
                        editSettings(failure = R.string.settings_photo_failed) { it.database.media.unlink(MediaOwner.Profile, id) }
                    }
                },
            )
            return
        }

        fun openSavedHistory(filters: SearchFilters) {
            if (!isCurrentEntryRoute(binding, route)) return
            binding.search.openWithFilters(filters)
            navigation.navigate(KladdeRoute.Search)
        }
        var moodPanel by remember(binding, route, feedPosition) { mutableStateOf<SavedMoodPanel?>(null) }
        val moodScope = rememberCoroutineScope()

        fun canUseMood() = moodScope.isActive && isCurrentEntryRoute(binding, route)

        fun openStoredMood(
            entryId: String?,
            savedDay: String,
        ) {
            if (!canUseMood() || moodPanel != null) return
            val day = runCatching { LocalDate.parse(savedDay) }.getOrNull() ?: return
            moodPanel = if (entryId == null) SavedMoodPanel.Day(day) else SavedMoodPanel.Recorded(day, entryId)
        }
        val moodOverlay: @Composable () -> Unit = {
            moodPanel?.let { shown ->
                val moods = remember(binding) { MoodRepository(binding.database.moodDao()) }
                SavedMoodPanelSheet(
                    shown,
                    moods,
                    config.portable.use24HourClockOverride,
                    onOpenEntry = { id ->
                        if (canUseMood() && moodPanel === shown) {
                            moodPanel = null
                            if (route != KladdeRoute.EntryDetail(id)) navigation.navigate(KladdeRoute.EntryDetail(id))
                        }
                    },
                    onOpenDay = { day ->
                        if (canUseMood() && moodPanel === shown && shown is SavedMoodPanel.Recorded && day == shown.day) {
                            moodPanel = SavedMoodPanel.Day(day, backTo = shown)
                        }
                    },
                    onClose = {
                        if (canUseMood() && moodPanel === shown) moodPanel = (shown as? SavedMoodPanel.Day)?.backTo
                    },
                )
            }
        }
        when (route) {
            KladdeRoute.Home, KladdeRoute.Composer -> {
                key(binding, route, feedPosition) {
                    val repository = remember { FeedRepository(binding.database) }
                    val tagging = remember(binding) { TaggingRepository(binding.database) }
                    val avatar by ownerAvatar(binding.database.media, owner.avatarId)
                    val people by produceState(emptyList<MentionPerson>(), binding) {
                        observeMentionPeople(binding.database.peopleDao()).collect { value = it }
                    }
                    val loadAvatar =
                        remember(binding) {
                            val media = binding.database.media
                            media::decodeAvatarBitmap
                        }
                    FeedScreen(
                        repository = repository,
                        position = feedPosition,
                        generation = binding.vault.generationId,
                        owner = owner.name,
                        avatar = avatar,
                        actions =
                            FeedActions(
                                profile = { navigation.navigate(KladdeRoute.Profile) },
                                search = {
                                    if (isCurrentEntryRoute(binding, route)) {
                                        binding.search.leavingSearch()
                                        navigation.navigate(KladdeRoute.Search)
                                    }
                                },
                                calendar = {
                                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Calendar)
                                },
                                openEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                                openMood = ::openStoredMood,
                                openDayMood = { day -> openStoredMood(null, day) },
                                openDay = { day ->
                                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.DayDetail(day))
                                },
                                openTag = { id ->
                                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDetail(id))
                                },
                                mapDay = { day ->
                                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.MapView("day", day))
                                },
                            ),
                        use24Hours = config.portable.use24HourClockOverride,
                        moodOverlay = moodOverlay,
                        tagging = tagging,
                        editor = { collapsed, availableHeight ->
                            val composer = binding.newComposer
                            DeliverDraftPhotos(binding, route, composer, config.portable.usePhotoTimestamp)
                            RenderDraftCamera(binding, route)
                            DeliverDraftLocation(binding, route, composer)
                            ComposerBar(
                                composer,
                                config.portable,
                                collapsed,
                                availableHeight,
                                launch =
                                    if (route == KladdeRoute.Composer) {
                                        ComposerLaunch.Quick
                                    } else {
                                        pendingComposerLaunch
                                    },
                                onLaunchHandled = { if (pendingComposerLaunch == it) pendingComposerLaunch = null },
                                openEntry = { id ->
                                    if (route == KladdeRoute.Composer) navigation.back()
                                    navigation.navigate(KladdeRoute.EntryDetail(id))
                                },
                                openLibrary = { chooseDraftPhotos(binding, route, it) },
                                openCamera = { openDraftCamera(binding, route, it) },
                                media = binding.database.media,
                                voiceNotes = binding.voiceNotes,
                                cloudSpeech = binding.cloudSpeech,
                                onOpenSourceSettings = { navigation.navigate(KladdeRoute.SourcesSettings) },
                                voice =
                                    VoiceComposerControls(
                                        binding.voiceCapture,
                                        start = { startVoice(binding, route, composer) },
                                        notice =
                                            voiceNotice ?: interruptedVoiceVault
                                                ?.takeIf { !it.isOpen }
                                                ?.let { R.string.voice_capture_failed },
                                    ),
                                onRequestCurrentLocation = { requestDraftLocation(binding, route) },
                                onRememberLocationChange = { remember ->
                                    editSettings {
                                        it.repository.updatePortablePreferences { prefs ->
                                            prefs.copy(rememberLocationOnPost = remember)
                                        }
                                    }
                                },
                                mapTiles = mapTiles,
                                tagging = tagging,
                                people = people,
                                loadAvatar = loadAvatar,
                            )
                        },
                    )
                }
                return
            }

            KladdeRoute.Calendar -> {
                val moods = remember(binding) { MoodRepository(binding.database.moodDao()) }
                SearchFilteredCalendar(
                    moods,
                    binding.searchRepository,
                    binding.calendarFilters,
                    binding.calendar,
                    rememberFeedClock(config.portable.use24HourClockOverride).today,
                    onOpenDay = { day ->
                        if (isCurrentEntryRoute(binding, route)) {
                            navigation.navigate(KladdeRoute.DayDetail(day.toString()))
                        }
                    },
                    onClose = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                )
                return
            }

            is KladdeRoute.DayDetail -> {
                val date = LocalDate.parse(route.localDay)
                val clock = rememberFeedClock(config.portable.use24HourClockOverride)
                val initial = remember(binding, route, clock.zone) { DayTimeline.open(date, clock.zone) }
                val sources = remember(initial.request) { DayTimelineLanes(initial) }
                val dayRepository = remember(binding) { DayRepository(binding.database, binding.vault) }
                val calendarProvider = remember(binding) { AndroidCalendarProvider(contentResolver) }
                val healthConnect = remember(binding) { AndroidHealthConnect(applicationContext, binding.sourceConsent) }
                var retry by remember(initial.request) { mutableStateOf(0) }
                val journal by key(initial.request, retry) {
                    produceState<Result<DayJournal>?>(null) {
                        try {
                            dayRepository.observe(initial.request).collect { value = Result.success(it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            value = Result.failure(failure)
                        }
                    }
                }
                val avatar by ownerAvatar(binding.database.media, owner.avatarId)

                fun open(destination: KladdeRoute) {
                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(destination)
                }

                fun step(to: LocalDate) {
                    if (isCurrentEntryRoute(binding, route)) {
                        navigation.moveDay(route, KladdeRoute.DayDetail(to.toString()))
                    }
                }
                val current = { isCurrentEntryRoute(binding, route) }
                val openCalendarRow =
                    rememberDayCalendarOpener(
                        consent = binding.sourceConsent,
                        provider = calendarProvider,
                        sources = sources,
                        retry = retry,
                        isCurrent = current,
                        selectedCalendars = binding.calendarSelections.selected,
                        onOpenView = { request ->
                            try {
                                startActivity(request.asReadOnlyIntent())
                            } catch (_: ActivityNotFoundException) {
                                // No viewer installed; keep Day Detail open.
                            }
                        },
                    )
                val gallery = remember(binding) { MediaStoreDayGallery(this, binding.sourceConsent) }
                val photos = rememberDayPhotoLane(gallery, sources, current)
                val healthSnapshot =
                    rememberDayHealthLane(
                        consent = binding.sourceConsent,
                        readHealth = healthConnect::read,
                        sources = sources,
                        retry = retry,
                        providerAvailable = healthConnect::isAvailable,
                    )
                LaunchedEffect(binding, sources) {
                    observeVisitDayLane(
                        binding.sourceConsent,
                        binding.visits::visitChanges,
                        binding.visits,
                        newTicket = { sources.load(DaySource.VISITS) },
                        publish = { ticket, result -> if (current()) sources.publish(ticket, result) },
                        invalidate = { ticket -> sources.invalidate(ticket) },
                    )
                }
                val timeline by sources.timeline.collectAsState()
                val dayMapPreview =
                    remember(binding, route.localDay, mapTiles) {
                        mapTiles?.let { tiles ->
                            observeDayMapPreview(tiles.status) {
                                MapRepository(binding.database, binding.vault).observePoints(MapScope.Day(route.localDay))
                            }
                        } ?: flowOf(emptyList())
                    }
                val dayMapPoints by key(dayMapPreview) { dayMapPreview.collectAsState(initial = emptyList()) }
                val openDayMap = { open(KladdeRoute.MapView("day", route.localDay)) }
                DayDetailScreen(
                    timeline = journal?.getOrNull()?.let(timeline::updateJournal) ?: timeline,
                    failed = journal?.isFailure == true,
                    clock = clock,
                    author = owner.name,
                    authorPortrait = avatar,
                    media = binding.database.media,
                    useFahrenheit = config.portable.resolvedTemperatureUnit() == TemperatureUnit.FAHRENHEIT,
                    onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                    onPreviousDay = date.minusDays(1).takeIf { it.year >= 1 }?.let { before -> { step(before) } },
                    onNextDay = date.plusDays(1).takeIf { date < clock.today }?.let { after -> { step(after) } },
                    onAdd = {
                        if (isCurrentEntryRoute(binding, route)) {
                            pendingComposerLaunch = ComposerLaunch.OnDay(date)
                            navigation.navigate(KladdeRoute.Home)
                        }
                    },
                    onOpenEntry = { id -> open(KladdeRoute.EntryDetail(id)) },
                    onOpenPerson = { id -> open(KladdeRoute.PersonDetail(id)) },
                    onOpenTag = { id -> open(KladdeRoute.TagDetail(id)) },
                    onOpenMood = ::openStoredMood,
                    onRetry = { retry++ },
                    onOpenMap = openDayMap,
                    mapHeader =
                        if (dayMapPoints.isNotEmpty()) {
                            {
                                DayMapHeader(
                                    points = dayMapPoints,
                                    tileSession = mapTiles,
                                    onOpenFullMap = openDayMap,
                                )
                            }
                        } else {
                            null
                        },
                    onOpenSource = openCalendarRow,
                    libraryCount = { DayLibraryCount(photos) },
                    libraryPhoto = { row, time -> DayLibraryPhotoRow(gallery, photos, row, time) },
                    libraryPaging = { DayPhotoPaging(photos, gallery, current) },
                    healthRow = { row ->
                        DayHealthRow(row, healthSnapshot, clock.zone, config.portable.use24HourClockOverride)
                    },
                    healthNotices = {
                        HealthAvailabilityNotices(
                            snapshot = healthSnapshot,
                            onOpenHealthSettings = { _ -> open(KladdeRoute.SourcesSettings) },
                        )
                    },
                    weatherContent = { saved ->
                        DayWeather(
                            day = initial.request,
                            places = saved.weatherPlaces,
                            consent = binding.sourceConsent,
                            unit = config.portable.resolvedTemperatureUnit(),
                            routeIsCurrent = current,
                            sharedSession = binding.weather,
                        )
                    },
                )
                DayGalleryViewer(
                    gallery,
                    photos,
                    current,
                    attach = { photo, viewerCurrent ->
                        gallery.withCurrentReference(initial.request, photo) { uri ->
                            binding.newComposer.attachGalleryPhoto(date, viewerCurrent) { draft ->
                                val intake = PhotoIntake(binding.database, binding.vault)
                                val request = intake.begin(draft, PhotoSource.PICKER) ?: return@attachGalleryPhoto false
                                try {
                                    intake.attachSelected(request, contentResolver, listOf(uri)).singleOrNull() is PhotoItem.Attached
                                } finally {
                                    request.cancel()
                                }
                            }
                        } ?: GalleryAttachment.UNAVAILABLE
                    },
                    onAttached = { open(KladdeRoute.Composer) },
                )
                moodOverlay()
                return
            }

            KladdeRoute.Search -> {
                fun open(destination: KladdeRoute) {
                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(destination)
                }
                SearchScreen(
                    binding.searchRepository,
                    binding.search,
                    SearchActions(
                        openEntry = { open(KladdeRoute.EntryDetail(it)) },
                        openPerson = { open(KladdeRoute.PersonDetail(it)) },
                        openTag = { open(KladdeRoute.TagDetail(it)) },
                        openRecording = { entryId, mediaId -> open(KladdeRoute.EntryRecording(entryId, mediaId)) },
                        close = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                    ),
                )
                return
            }

            is KladdeRoute.EntryDetail, is KladdeRoute.EntryRecording -> {
                val recording = route as? KladdeRoute.EntryRecording
                val entryId = recording?.entryId ?: (route as KladdeRoute.EntryDetail).entryId
                key(binding, route) {
                    val entries = remember(binding) { EntriesRepository(binding.database) }
                    val social = remember(binding) { SocialRepository(binding.database) }
                    val tagging = remember(binding) { TaggingRepository(binding.database) }
                    val scope = rememberCoroutineScope()
                    val textShare =
                        remember(scope, entries) {
                            val isCurrent = { scope.isActive && isCurrentEntryRoute(binding, route) }
                            EntryTextShareHost(isCurrent) { revision, text ->
                                if (!isCurrent()) {
                                    false
                                } else {
                                    val saved = entries.getEntry(entryId)
                                    if (saved == null || saved.revision != revision || saved.body != text || !isCurrent()) {
                                        false
                                    } else {
                                        startActivity(entryTextChooser(text))
                                        true
                                    }
                                }
                            }
                        }
                    val photoShare =
                        remember(scope, binding) {
                            val isCurrent = { scope.isActive && isCurrentEntryRoute(binding, route) }
                            val confirmation =
                                PhotoShareConfirmation(binding.database.mediaDao()) {
                                    isCurrent() && it.entryId == entryId
                                }
                            EntryPhotoShareHost(
                                isCurrent = isCurrent,
                                prepare = { entryId, mediaId ->
                                    val request = confirmation.begin(entryId, mediaId) ?: return@EntryPhotoShareHost null
                                    val selected =
                                        confirmation.resolve(request) ?: run {
                                            confirmation.cancel(request)
                                            return@EntryPhotoShareHost null
                                        }
                                    val prepared =
                                        withContext(Dispatchers.IO) {
                                            val raw = binding.database.media.readSelectedPublishedPhoto(selected) ?: return@withContext null
                                            try {
                                                PreparedSharePhoto.fromSelectedBytes(request, selected, raw)
                                            } finally {
                                                raw.fill(0)
                                            }
                                        }
                                    confirmation.present(request, prepared)
                                },
                                cancel = { preview ->
                                    if (preview != null) confirmation.cancel(preview.request)
                                },
                                onConfirmed = { preview ->
                                    val confirmed = confirmation.confirm(preview) ?: return@EntryPhotoShareHost false
                                    val bytes =
                                        try {
                                            confirmed.copyBytes()
                                        } finally {
                                            confirmed.clear()
                                        } ?: return@EntryPhotoShareHost false
                                    val uri =
                                        try {
                                            SharedPhotoProvider.stage(this@MainActivity, bytes, confirmed.mime)
                                        } finally {
                                            bytes.fill(0)
                                        } ?: return@EntryPhotoShareHost false
                                    activeShareUri = uri
                                    try {
                                        shareLauncher.launch(entryPhotoChooser(uri, confirmed.mime))
                                        true
                                    } catch (_: ActivityNotFoundException) {
                                        SharedPhotoProvider.revoke(this@MainActivity, uri)
                                        activeShareUri = null
                                        false
                                    }
                                },
                                close = confirmation::close,
                            )
                        }
                    EntryDetailScreen(
                        entryId,
                        binding.detailRepository,
                        entries,
                        onClose = {
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) navigation.back()
                        },
                        onEdit = { id ->
                            if (id == entryId && scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.EntryEdit(id))
                            }
                        },
                        use24Hours = config.portable.use24HourClockOverride,
                        social = social,
                        onOpenRelatedEntry = { id ->
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.EntryDetail(id))
                            }
                        },
                        onReply = { rootId ->
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.EntryReply(rootId))
                            }
                        },
                        textShare = textShare,
                        photoShare = photoShare,
                        media = binding.database.media,
                        voiceNotes = binding.voiceNotes,
                        cloudSpeech = binding.cloudSpeech,
                        onOpenSourceSettings = {
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.SourcesSettings)
                            }
                        },
                        requestedRecordingId = recording?.mediaId,
                        speech = binding.speech,
                        linkPreviews = remember(binding) { LinkPreviewSession(binding.sourceConsent) },
                        onOpenLink = { link ->
                            scope.isActive && isCurrentEntryRoute(binding, route) &&
                                openJournalBrowser(this@MainActivity, link)
                        },
                        tagging = tagging,
                        onOpenTag = { id ->
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.TagDetail(id))
                            }
                        },
                        onOpenPerson = { personId ->
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.PersonDetail(personId))
                            }
                        },
                        onOpenMood = ::openStoredMood,
                        mapTiles = mapTiles,
                        onOpenMap = {
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.MapView("entry", entryId))
                            }
                        },
                    )
                    moodOverlay()
                }
                return
            }

            is KladdeRoute.EntryEdit -> {
                key(binding, route) { EditDestination(route, binding, config.portable, mapTiles) }
                return
            }

            is KladdeRoute.EntryReply -> {
                key(binding, route) { ReplyDestination(route, binding, config.portable, mapTiles) }
                return
            }

            KladdeRoute.Settings -> {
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

            KladdeRoute.Backup -> {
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

            KladdeRoute.Export -> {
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

            KladdeRoute.RemindersSettings -> {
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

            KladdeRoute.SourcesSettings -> {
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

            KladdeRoute.Profile -> {
                val avatar by ownerAvatar(binding.database.media, owner.avatarId)
                val profile = remember(binding) { ProfileRepository(binding.database) }
                val civilDay = rememberFeedClock(config.portable.use24HourClockOverride).today
                val month = YearMonth.from(civilDay)
                val profileScope = rememberCoroutineScope()
                var editingIdentity by remember(binding, route) { mutableStateOf<Any?>(null) }
                val currentEditor = editingIdentity
                if (currentEditor != null) {
                    fun currentEdit() = profileScope.isActive && isCurrentEntryRoute(binding, route) && editingIdentity === currentEditor
                    BackHandler { editingIdentity = null }
                    OwnerIdentitySetupScreen(
                        owner,
                        avatar,
                        data.saving,
                        data.error ?: R.string.settings_photo_failed.takeIf { photoPickerUnavailable },
                        onComplete = { name ->
                            if (currentEdit()) {
                                editSettings(afterSaving = { if (currentEdit()) editingIdentity = null }) {
                                    it.repository.ensureOwnerProfile(name, defaultName)
                                }
                            }
                        },
                        onChoosePhoto = {
                            if (currentEdit()) {
                                photoPickerUnavailable = false
                                val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                                val launched =
                                    openPrivatePicker(picker) { result ->
                                        val uri = result.data?.data
                                        if (result.resultCode == RESULT_OK && uri != null && currentEdit()) {
                                            editSettings(failure = R.string.settings_photo_failed) { active ->
                                                active.database.media.importOwnerPhoto(contentResolver, uri)
                                            }
                                        }
                                    }
                                if (!launched) photoPickerUnavailable = true
                            }
                        },
                        onRemovePhoto = {
                            if (currentEdit()) {
                                owner.avatarId?.let { id ->
                                    editSettings(failure = R.string.settings_photo_failed) { active ->
                                        active.database.media.unlink(MediaOwner.Profile, id)
                                    }
                                }
                            }
                        },
                        onClose = { editingIdentity = null },
                    )
                    return
                }
                val monthActivity by key(binding, month) {
                    produceState<ProfileMonth?>(null) {
                        try {
                            profile.observeMonth(month).collect { value = it }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            value = null
                        }
                    }
                }
                val activity by key(binding, civilDay) {
                    produceState<Result<ProfileOverview>?>(null) {
                        try {
                            profile.observeOverview(civilDay).collect { value = Result.success(it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (problem: Exception) {
                            value = Result.failure(problem)
                        }
                    }
                }
                OwnerProfileScreen(
                    owner,
                    avatar,
                    onSettings = { navigation.navigate(KladdeRoute.Settings) },
                    onClose = navigation::back,
                    onBookmarks = { navigation.navigate(KladdeRoute.Bookmarks) },
                    scrollState = profileScroll,
                    activity = activity,
                    frequency = monthActivity?.graph().orEmpty(),
                    onActivityDay = { day -> openSavedHistory(SearchFilters(dates = SearchDates(day, day))) },
                    onEditIdentity = {
                        if (isCurrentEntryRoute(binding, route)) {
                            editingIdentity = Any()
                            photoPickerUnavailable = false
                        }
                    },
                    onStatistics = {
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.Statistics)
                    },
                    onMemories = {
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.OnThisDay)
                    },
                    onPeople = { navigation.navigate(KladdeRoute.PeopleDirectory) },
                    onTags = {
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDirectory)
                    },
                    onMap = {
                        if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.MapView("journal"))
                    },
                )
                return
            }

            KladdeRoute.OnThisDay -> {
                val current = { isCurrentEntryRoute(binding, route) }
                val clock = rememberFeedClock(config.portable.use24HourClockOverride)
                val selected by binding.anniversaryDate.collectAsState()
                var choosing by remember(binding) { mutableStateOf(false) }
                val selectedDay = selected ?: clock.today
                val target = Anniversary(MonthDay.from(selectedDay), clock.today, clock.zone)
                val repo = remember(binding) { MemoriesRepository(binding.database, binding.vault) }
                val posts by key(binding, target) {
                    produceState<Result<List<AnniversaryPostRow>>?>(null) {
                        try {
                            repo.observe(target).collect { if (current()) value = Result.success(it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            if (current()) value = Result.failure(failure)
                        }
                    }
                }
                val gallery = remember(binding) { MediaStoreDayGallery(this, binding.sourceConsent) }
                val photos = rememberAnniversaryPhotos(gallery, target, current)
                val groups =
                    remember(target, posts, photos.days) {
                        groupMemories(target, posts?.getOrNull().orEmpty(), photos.days)
                    }

                fun open(next: KladdeRoute) {
                    if (current()) navigation.navigate(next)
                }
                MemoriesScreen(
                    target,
                    clock,
                    groups,
                    posts == null || photos.isLoading,
                    posts?.isFailure == true,
                    gallery,
                    photos.revision,
                    onBack = { if (current()) navigation.back() },
                    onChooseDate = { if (current()) choosing = true },
                    onToday = { if (current()) binding.anniversaryDate.value = null },
                    onCalendar = { open(KladdeRoute.Calendar) },
                    onOpenDay = { open(KladdeRoute.DayDetail(it.toString())) },
                    onOpenEntry = { open(KladdeRoute.EntryDetail(it)) },
                )
                if (choosing) {
                    AnniversaryDateDialog(selectedDay, clock.today, { choosing = false }) {
                        if (current()) binding.anniversaryDate.value = it
                        choosing = false
                    }
                }
                return
            }

            KladdeRoute.Statistics -> {
                val profile = remember(binding) { ProfileRepository(binding.database) }
                val initial = YearMonth.from(rememberFeedClock(config.portable.use24HourClockOverride).today)
                val month = statisticsPosition.month ?: initial
                val scope = rememberCoroutineScope()
                var retry by remember(binding, month) { mutableStateOf(0) }
                val stats by key(binding, month, retry) {
                    produceState<Result<ProfileMonth>?>(null) {
                        try {
                            profile.observeMonth(month).collect { value = Result.success(it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            value = Result.failure(failure)
                        }
                    }
                }
                StatisticsScreen(
                    month,
                    stats,
                    statisticsPosition,
                    onMonth = { picked ->
                        if (isCurrentEntryRoute(binding, route) && picked.year in 1..9999) {
                            statisticsPosition.month = picked
                            scope.launch { statisticsPosition.scroll.scrollToItem(0) }
                        }
                    },
                    onDay = { day -> openSavedHistory(SearchFilters(dates = SearchDates(day, day))) },
                    onGroup = { filters ->
                        openSavedHistory(filters.copy(dates = SearchDates(month.atDay(1), month.atEndOfMonth())))
                    },
                    onOpenMap = { pickedMonth ->
                        if (isCurrentEntryRoute(binding, route)) {
                            navigation.navigate(KladdeRoute.MapView("month", pickedMonth.toString()))
                        }
                    },
                    onRetry = { retry++ },
                    onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                )
                return
            }

            KladdeRoute.PeopleDirectory -> {
                key(binding) {
                    val people = remember(binding) { PeopleRepository(binding.database) }
                    PeopleDirectoryScreen(
                        repository = people,
                        media = binding.database.media,
                        onOpenPerson = { id -> navigation.navigate(KladdeRoute.PersonDetail(id)) },
                        onClose = navigation::back,
                    )
                }
                return
            }

            is KladdeRoute.PersonDetail -> {
                key(binding, route) {
                    val people = remember(binding) { PeopleRepository(binding.database, binding.database.notes) }
                    PersonDetailScreen(
                        personId = route.personId,
                        repository = people,
                        media = binding.database.media,
                        pendingPhoto = pendingPersonPhoto,
                        onClearPendingPhoto = { pendingPersonPhoto = null },
                        onPickPhoto = ::openPersonPhotoPicker,
                        onOpenPerson = { id -> navigation.navigate(KladdeRoute.PersonDetail(id)) },
                        onOpenEntry = { id -> navigation.navigate(KladdeRoute.EntryDetail(id)) },
                        onAddPost = { person ->
                            pendingComposerLaunch = ComposerLaunch.Mention(person.id, person.handle, ++launchNonce)
                            navigation.navigate(KladdeRoute.Home)
                        },
                        use24Hours = config.portable.use24HourClockOverride,
                        privateNotes = binding.database.notes,
                        onClose = navigation::back,
                    )
                }
                return
            }

            KladdeRoute.TagDirectory -> {
                key(binding) {
                    val tags = remember(binding) { TagsRepository(binding.database) }
                    AlbumTagLibraryRoute(
                        repository = tags,
                        state = tagNavigation.directory,
                        onBack = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                        onOpenTag = { id ->
                            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.TagDetail(id.value))
                        },
                    )
                }
                return
            }

            is KladdeRoute.TagDetail -> {
                key(binding, route) {
                    val tags = remember(binding) { TagsRepository(binding.database) }
                    val tagId = AlbumTagId(route.tagId)
                    val activity = remember(binding, route) { tagNavigation.detail(tagId) }
                    val scope = rememberEntryComposerScope(binding, route)
                    AlbumTagDetailRoute(
                        repository = tags,
                        tagId = tagId,
                        today = LocalDate.now(),
                        state = activity,
                        actions =
                            AlbumTagActions(
                                back = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
                                openPost = { id ->
                                    if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.EntryDetail(id))
                                },
                                write = { post ->
                                    if (post.tag == tagId && isCurrentEntryRoute(binding, route)) {
                                        scope.launch {
                                            val tag = tags.get(tagId.value)
                                            if (tag != null && isCurrentEntryRoute(binding, route)) {
                                                pendingComposerLaunch = ComposerLaunch.Tag(tag, post.day, ++launchNonce)
                                                navigation.navigate(KladdeRoute.Home)
                                            }
                                        }
                                    }
                                },
                            ),
                    )
                }
                return
            }

            KladdeRoute.Bookmarks -> {
                key(binding) {
                    val bookmarks = remember(binding) { SocialRepository(binding.database).observeBookmarks() }
                    val scope = rememberCoroutineScope()
                    BookmarksScreen(
                        bookmarks,
                        onClose = {
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) navigation.back()
                        },
                        onOpenEntry = { id ->
                            if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.EntryDetail(id))
                            }
                        },
                        use24Hours = config.portable.use24HourClockOverride,
                    )
                }
                return
            }

            is KladdeRoute.MapView -> {
                key(binding, route) {
                    val mapScope = MapScope.fromRoute(route)
                    val repository = remember(binding) { MapRepository(binding.database, binding.vault) }
                    val pointsFlow = remember(repository, mapScope) { repository.observePoints(mapScope) }
                    val visitCollectionState by binding.visitStatus.collectAsState()
                    MapScreen(
                        scope = mapScope,
                        pointsFlow = pointsFlow,
                        tileSession = mapTiles,
                        cameraStore = mapCameras,
                        onClose = {
                            if (isCurrentEntryRoute(binding, route)) navigation.back()
                        },
                        onOpenEntry = { id ->
                            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.EntryDetail(id))
                        },
                        onOpenPhoto = { entryId, mediaId ->
                            if (isCurrentEntryRoute(binding, route)) {
                                navigation.navigate(KladdeRoute.EntryPhoto(entryId, mediaId))
                            }
                        },
                        onOpenSources = {
                            if (isCurrentEntryRoute(binding, route)) navigation.navigate(KladdeRoute.SourcesSettings)
                        },
                        visitCollectionActive = visitCollectionState == VisitCollectionStatus.PASSIVE_ONLY,
                        onStopVisits = { changeSource(JournalSource.VISITS, false) },
                        onClearVisits = ::clearSavedVisits,
                    )
                }
                return
            }

            is KladdeRoute.EntryPhoto -> {
                key(binding, route) {
                    val linked by produceState<com.kladde.app.database.LinkedPhotoMetadata?>(initialValue = null, binding, route) {
                        value =
                            try {
                                binding.database.mediaDao().findLinkedPhoto(route.entryId, route.mediaId)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                    }
                    val current = linked
                    if (current != null) {
                        PhotoViewerDialog(
                            media = binding.database.media,
                            mediaIds = listOf(current.mediaId),
                            initialIndex = 0,
                            onClose = {
                                if (isCurrentEntryRoute(binding, route)) navigation.back()
                            },
                        )
                    } else {
                        UnavailableRouteScreen(route) {
                            if (isCurrentEntryRoute(binding, route)) navigation.back()
                        }
                    }
                }
                return
            }

            KladdeRoute.Restore -> {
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

            else -> {
                Unit
            }
        }
        UnavailableRouteScreen(route, navigation::back)
    }

    private fun publicRestoreState(): VaultState? {
        if (!initialized || !publicRestore || presentationFailed) return null
        return vaultController.state.value.takeIf { it is VaultState.New || it is VaultState.RecoveryRequired }
    }

    private fun finishPublicRestoreSelection() {
        if (!foregroundReady) return
        val state = publicRestoreState() ?: return
        authorizedPublicRestore?.let {
            authorizedPublicRestore = null
            if (it.first == state) restoreDocument = it.second
        }
        val document = waitingPublicRestore ?: return
        waitingPublicRestore = null
        restoreAuthentication =
            lifecycleScope.launch {
                val result =
                    AndroidDeviceCredential.authenticate(
                        activity = this@MainActivity,
                        title = getString(R.string.guard_restore),
                        subtitle = getString(R.string.action_unlock),
                    )
                if (publicRestoreState() == state) {
                    if (result == AuthResult.Success) {
                        authorizedPublicRestore = state to document
                    } else {
                        restoreAuthenticationError = true
                    }
                }
                finishPublicRestoreSelection()
            }
    }

    private fun closePublicRestore() {
        restoreAuthentication?.cancel()
        waitingPublicRestore = null
        authorizedPublicRestore = null
        restoreDocument = null
        restoreAuthenticationError = false
        publicRestorePickerPending = false
        publicRestore = false
    }

    @Composable
    private fun PublicRestoreDestination() {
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

    private fun restoreActions(
        firstJournal: Boolean,
        backUpFirst: (() -> Unit)? = null,
    ) = RestoreReplacementActions(firstJournal, backUpFirst, restoreCoordinator::review, ::submitReplacement)

    private fun submitReplacement(review: ReplacementReview): Boolean {
        if (restoringReplacement?.isActive == true || authJob?.isActive == true || !foregroundReady) return false
        val previous = review.previous?.generationId
        if (previous == null && publicRestoreState() != VaultState.New) return false
        if (previous != null && (
                navigation.visible.value.route != KladdeRoute.Restore ||
                    ownerSettings.get()?.vault?.generationId != previous
            )
        ) {
            return false
        }

        fun current(): Boolean {
            if (isDestroyed || !foregroundReady || presentationFailed) return false
            return when (val vault = vaultController.state.value) {
                VaultState.New -> {
                    previous == null && publicRestore
                }

                is VaultState.Open -> {
                    vault.session.generationId == previous &&
                        navigation.visible.value.route == KladdeRoute.Restore
                }

                is VaultState.Locked -> {
                    vault.generationId == previous
                }

                else -> {
                    false
                }
            }
        }
        restoringReplacement =
            lifecycleScope.launch {
                try {
                    val result =
                        restoreCoordinator.install(review, ::current) {
                            val answer =
                                AndroidDeviceCredential.authenticate(
                                    activity = this@MainActivity,
                                    title =
                                        getString(
                                            if (previous ==
                                                null
                                            ) {
                                                R.string.restore_install_confirm_new
                                            } else {
                                                R.string.restore_install_confirm_replace
                                            },
                                        ),
                                    subtitle = getString(R.string.action_unlock),
                                )
                            if (answer != AuthResult.Success) {
                                answer
                            } else {
                                withTimeoutOrNull(15_000) {
                                    snapshotFlow { foregroundReady && !presentationFailed }.first { it }
                                    answer
                                } ?: AuthResult.Cancelled
                            }
                        }
                    if (result != ReplacementResult.NOT_APPLIED) {
                        restoreDocument = null
                        closePublicRestore()
                        navigation.resetAfterRestore()
                        refreshNavigation()
                    }
                    val message =
                        when (result) {
                            ReplacementResult.NOT_APPLIED -> R.string.restore_install_unchanged
                            ReplacementResult.SELECTED_AWAITING_COLD_OPEN -> R.string.restore_install_unlock_to_verify
                            ReplacementResult.NEEDS_RECOVERY -> R.string.restore_install_check_selection
                        }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, R.string.restore_install_check_selection, Toast.LENGTH_LONG).show()
                } finally {
                    closeDetachedPreview(review.preview)
                    restoreDocument = null
                }
            }
        return true
    }

    @Composable
    private fun EditDestination(
        route: KladdeRoute.EntryEdit,
        binding: OwnerSettingsSession,
        preferences: PortablePreferences,
        mapTiles: MapTileSession?,
    ) {
        val entries = remember(binding) { EntriesRepository(binding.database) }
        val scope = rememberEntryComposerScope(binding, route)
        val controller =
            remember(scope, entries) {
                ComposerController(VaultComposerDrafts(entries, DraftSlot.Edit(route.entryId)), scope)
            }

        fun finish(savedId: String? = null) {
            if (!scope.isActive || !isCurrentEntryRoute(binding, route)) return
            scope.cancel()
            navigation.back()
            if (savedId != null && savedId != route.entryId) {
                navigation.navigate(KladdeRoute.EntryDetail(savedId))
            }
        }

        val people by produceState(emptyList<MentionPerson>(), binding) {
            observeMentionPeople(binding.database.peopleDao()).collect { value = it }
        }
        val loadAvatar =
            remember(binding) {
                val media = binding.database.media
                media::decodeAvatarBitmap
            }
        DeliverDraftPhotos(binding, route, controller, preferences.usePhotoTimestamp)
        RenderDraftCamera(binding, route)
        DeliverDraftLocation(binding, route, controller)
        EntryEditScreen(
            route.entryId,
            controller,
            entries,
            preferences,
            onClose = { finish() },
            onSaved = { finish(it) },
            tagging = remember(binding) { TaggingRepository(binding.database) },
            mapTiles = mapTiles,
            openLibrary = { chooseDraftPhotos(binding, route, it) },
            openCamera = { openDraftCamera(binding, route, it) },
            media = binding.database.media,
            voiceNotes = binding.voiceNotes,
            voice =
                VoiceComposerControls(
                    binding.voiceCapture,
                    start = { startVoice(binding, route, controller) },
                    notice = voiceNotice,
                    discardOnExit = true,
                ),
            cloudSpeech = binding.cloudSpeech,
            onOpenSourceSettings = {
                if (isCurrentEntryRoute(binding, route)) {
                    navigation.navigate(KladdeRoute.SourcesSettings)
                }
            },
            onRequestCurrentLocation = { requestDraftLocation(binding, route) },
            onRememberLocationChange = { remember ->
                editSettings {
                    it.repository.updatePortablePreferences { prefs ->
                        prefs.copy(rememberLocationOnPost = remember)
                    }
                }
            },
            people = people,
            loadAvatar = loadAvatar,
        )
    }

    @Composable
    private fun ReplyDestination(
        route: KladdeRoute.EntryReply,
        binding: OwnerSettingsSession,
        preferences: PortablePreferences,
        mapTiles: MapTileSession?,
    ) {
        val entries = remember(binding) { EntriesRepository(binding.database) }
        EntryReplyScreen(
            route.rootId,
            entries,
            onClose = { if (isCurrentEntryRoute(binding, route)) navigation.back() },
        ) { availableHeight ->
            val scope = rememberEntryComposerScope(binding, route)
            val controller =
                remember(scope, entries) {
                    ComposerController(VaultComposerDrafts(entries, DraftSlot.Reply(route.rootId)), scope)
                }
            val state by controller.state.collectAsState()
            LaunchedEffect(state.posted) {
                val receipt = state.posted ?: return@LaunchedEffect
                if (scope.isActive && isCurrentEntryRoute(binding, route)) {
                    scope.cancel()
                    navigation.back()
                    navigation.navigate(KladdeRoute.EntryDetail(receipt.entryId))
                }
            }
            val people by produceState(emptyList<MentionPerson>(), binding) {
                observeMentionPeople(binding.database.peopleDao()).collect { value = it }
            }
            val loadAvatar = remember(binding) { binding.database.media::decodeAvatarBitmap }
            DeliverDraftPhotos(binding, route, controller, preferences.usePhotoTimestamp)
            RenderDraftCamera(binding, route)
            ComposerBar(
                controller,
                preferences,
                collapse = false,
                availableHeight = availableHeight,
                openLibrary = { chooseDraftPhotos(binding, route, it) },
                openCamera = { openDraftCamera(binding, route, it) },
                media = binding.database.media,
                voiceNotes = binding.voiceNotes,
                voice =
                    VoiceComposerControls(
                        binding.voiceCapture,
                        start = { startVoice(binding, route, controller) },
                        notice = voiceNotice,
                        discardOnExit = true,
                    ),
                people = people,
                loadAvatar = loadAvatar,
                tagging = remember(binding) { TaggingRepository(binding.database) },
                mapTiles = mapTiles,
            )
        }
    }

    @Composable
    private fun rememberEntryComposerScope(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
    ): CoroutineScope {
        val scope =
            remember(binding, route) {
                val vaultContext = binding.vault.scope.coroutineContext
                CoroutineScope(vaultContext + SupervisorJob(vaultContext[Job]) + Dispatchers.Main.immediate)
            }
        DisposableEffect(scope) {
            onDispose { scope.cancel() }
        }
        return scope
    }

    private fun isCurrentEntryRoute(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
    ): Boolean = ownerSettings.get() === binding && canShowPrivate() && navigation.visible.value.route == route

    companion object {
        const val EXTRA_TARGET_ID = "com.kladde.app.extra.TARGET_ID"
        private const val SAVED_NAVIGATION = "kladde.navigation"
        private const val PICKER_KEY = "kladde.private-picker"
        private const val CAMERA_KEY = "kladde.stock-camera"
        private const val LOCATION_PERMISSION_KEY = "kladde.location-permission"
        private const val PERMISSION_FLOW_GRACE_MS = 2 * 60 * 1000L
    }
}
