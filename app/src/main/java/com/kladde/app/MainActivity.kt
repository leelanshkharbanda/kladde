package com.kladde.app

import android.Manifest
import android.app.Activity.RESULT_OK
import android.app.KeyguardManager
import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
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
import com.kladde.app.backup.AndroidBackupDocument
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerLaunch
import com.kladde.app.consent.AndroidSourceAccess
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeDarkColors
import com.kladde.app.design.KladdeLightColors
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import com.kladde.app.entries.DraftId
import com.kladde.app.events.openCalendarSelections
import com.kladde.app.export.ExportApproval
import com.kladde.app.export.PickedReadableExport
import com.kladde.app.export.ReadableExportDocuments
import com.kladde.app.feed.FeedPosition
import com.kladde.app.importer.RestoreDocument
import com.kladde.app.importer.RestorePreview
import com.kladde.app.importer.RestoreReplacementActions
import com.kladde.app.importer.closeDetachedPreview
import com.kladde.app.importer.sweepDetachedRestore
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.maps.MapCameraStore
import com.kladde.app.maps.MapTileSession
import com.kladde.app.media.MediaOwner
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
import com.kladde.app.navigation.paneTitleRes
import com.kladde.app.people.PendingAvatarCrop
import com.kladde.app.people.decodeAvatarSource
import com.kladde.app.photos.DraftCameraOutput
import com.kladde.app.photos.PhotoIntake
import com.kladde.app.photos.PhotoPicker
import com.kladde.app.photos.PhotoRequest
import com.kladde.app.photos.PhotoSource
import com.kladde.app.photos.closeCameraInput
import com.kladde.app.placement.CurrentLocationAccess
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.profile.StatisticsPosition
import com.kladde.app.reminders.InlineReplyGrantMirror
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.reminders.ReminderScheduler
import com.kladde.app.restore.AndroidRestoreCoordinator
import com.kladde.app.restore.GenerationRecovery
import com.kladde.app.restore.ReplacementResult
import com.kladde.app.restore.ReplacementReview
import com.kladde.app.restore.RestoreCompletionDialog
import com.kladde.app.search.SearchFilters
import com.kladde.app.settings.AppLanguage
import com.kladde.app.settings.AppThemeMode
import com.kladde.app.settings.OwnerIdentitySetupScreen
import com.kladde.app.settings.OwnerSettingsSession
import com.kladde.app.settings.OwnerSettingsState
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.settings.importOwnerPhoto
import com.kladde.app.settings.ownerAvatar
import com.kladde.app.settings.platformLocaleUpdate
import com.kladde.app.social.SharedPhotoProvider
import com.kladde.app.tags.AlbumTagNavigationState
import com.kladde.app.vault.AndroidDeviceCredential
import com.kladde.app.vault.AndroidKeystoreKeyWrapper
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.visits.AndroidVisitOwnerActions
import com.kladde.app.visits.VisitCollectionStatus
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : FragmentActivity() {
    private lateinit var vaultController: VaultController
    private lateinit var restoreCoordinator: AndroidRestoreCoordinator
    internal lateinit var navigation: KladdeNavigationState
    private lateinit var content: ComposeView
    private lateinit var curtain: View
    internal var revealOnDraw: OneShotPreDrawListener? = null
    private var windowShowsPrivate = false
    private var initialized by mutableStateOf(false)
    internal var foregroundReady by mutableStateOf(false)
    private var windowFocused by mutableStateOf(false)
    private var presentationFailed by mutableStateOf(false)
    private var suppressAutoUnlock by mutableStateOf(false)
    private var pendingPermissionFlows = 0
    private var presentationTicket = 0
    private var pendingUnlockedPresentation: Int? = null
    internal val ownerSettings = AtomicReference<OwnerSettingsSession?>()
    private var publicRestore by mutableStateOf(false)
    internal var restoreDocument by mutableStateOf<RestoreDocument?>(null)
    internal var waitingPublicRestore: RestoreDocument? = null
    private var authorizedPublicRestore: Pair<VaultState, RestoreDocument>? = null
    internal var restoreAuthentication: Job? = null
    private var restoringReplacement: Job? = null
    private var restoreNotice: GenerationRecovery? = null
    private var verifiedRestoreCounts: RestorePreview? = null
    private var restoreCompletion by mutableStateOf<RestorePreview?>(null)
    internal var restoreAuthenticationError by mutableStateOf(false)
    internal var publicRestorePickerPending = false
    internal val publicRestorePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = publicRestorePickerPending
        publicRestorePickerPending = false
        if (expected && publicRestoreState() != null && result.resultCode == RESULT_OK) {
            waitingPublicRestore = RestoreDocument.fromPicker(this, result.data?.data)
            finishPublicRestoreSelection()
        }
    }
    internal var photoPickerUnavailable by mutableStateOf(false)
    internal var pendingPersonPhoto by mutableStateOf<PendingAvatarCrop?>(null)
    internal var pickedReadableExport by mutableStateOf<PickedReadableExport?>(null)
    internal var createdBackupDocument by mutableStateOf<AndroidBackupDocument?>(null)
    internal var pendingComposerLaunch by mutableStateOf<ComposerLaunch?>(null)
    internal var launchNonce = 0L
    private var authJob: Job? = null

    // The native window covers immediately; ordered lifecycle effects may close a database on IO.
    // This queue drains the final lock even after lifecycleScope is cancelled on destruction.
    private val vaultEvents = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val externalPicker = GuardedPicker<ActivityResult>()
    private val cameraResult = GuardedPicker<Unit>()
    internal val locationPermissionGate = GuardedPicker<Map<String, Boolean>>()
    internal var pickedDraftPhotos by mutableStateOf<PickedDraftPhotos?>(null)
    internal var draftCamera by mutableStateOf<DraftCameraConsent?>(null)
    private var cameraOutput: DraftCameraOutput? = null
    private var cameraInput: InputStream? = null
    private var cameraExpiry: Job? = null
    internal var pendingDraftLocation by mutableStateOf<PendingDraftLocation?>(null)

    internal class PendingDraftLocation(
        val binding: OwnerSettingsSession,
        val route: KladdeRoute,
        val granted: Boolean,
    )

    internal sealed interface DraftPhotoInput {
        class Library(val uris: List<Uri>) : DraftPhotoInput
        class Camera(val stream: InputStream) : DraftPhotoInput
    }

    internal class PickedDraftPhotos(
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

    internal class DraftCameraConsent(val binding: OwnerSettingsSession, val route: KladdeRoute, val draft: DraftId)
    private lateinit var pickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var cameraLauncher: ActivityResultLauncher<Intent>
    internal lateinit var locationPermissionLauncher: ActivityResultLauncher<Array<String>>
    private val securitySettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        lifecycleScope.launch { vaultController.initialize() }
    }
    private val platformSources by lazy { AndroidSourceAccess(applicationContext) }
    internal var sourceAccessFailed by mutableStateOf(false)
    private var accessChange: Pair<SourceConsentGate, SourceConsentGate.AccessChange>? = null
    private var microphonePending = false
    internal var voiceNotice by mutableStateOf<Int?>(null)
    internal var interruptedVoiceVault by mutableStateOf<VaultSession?>(null)
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        endPermissionFlow()
        microphonePending = false
        voiceNotice = if (granted) R.string.voice_microphone_ready else R.string.voice_microphone_denied
    }

    private val sourcePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        endPermissionFlow()
        finishSourceAccessChange()
    }
    private val sourceSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        endPermissionFlow()
        finishSourceAccessChange()
    }
    internal var remindersAllowed by mutableStateOf(false)
    internal val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            endPermissionFlow()
            remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)
            ReminderScheduler.rescheduleAll(this)
        }
    internal val reminderSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            endPermissionFlow()
            remindersAllowed = ReminderScheduler.areNotificationsAllowed(this)
            ReminderScheduler.rescheduleAll(this)
        }
    internal var activeShareUri: Uri? = null
    internal val shareLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SharedPhotoProvider.revoke(this, activeShareUri)
        activeShareUri = null
    }
    private val deviceLockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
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
                Intent.ACTION_USER_PRESENT -> recheckDeviceUnlock()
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
        restoreCoordinator = AndroidRestoreCoordinator(
            applicationContext, wrapping, vaultMetadata, { vaultController },
            { ownerSettings.get()?.let { it.vault to it.database } },
        )
        vaultController = VaultController(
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
                val sourceConsent = SourceConsentGate.open(VaultSourceConsentStore(database, session)) { source ->
                    if (session.isOpen) platformSources.check(source) else SourceAccess.UNAVAILABLE
                }
                session.registerResource(sourceConsent)
                val inlineRepliesEnabled = database.preferenceDao().get(ReminderInlineCapture.PREF_KEY) == "1"
                val binding = OwnerSettingsSession(
                    session, database, repository, snapshot,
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
                                        com.kladde.app.database.VaultPreferenceEntity(ReminderInlineCapture.PREF_KEY, "0"),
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
                session.registerResource(Closeable {
                    ownerSettings.compareAndSet(binding, null)
                    pendingPersonPhoto = null
                    pendingComposerLaunch = null
                })
                vaultController.setLockTimeout(snapshot.security.resolvedLockTimeout())
            },
        )
        CoroutineScope(Dispatchers.Main.immediate).launch {
            for (event in vaultEvents) event()
        }

        // Register across STOP so raw results go to the in-memory gate, never saved route state.
        pickerLauncher = activityResultRegistry.register(PICKER_KEY, ActivityResultContracts.StartActivityForResult()) { result ->
            externalPicker.receive(result)
            refreshNavigation()
        }
        cameraLauncher = activityResultRegistry.register(
            CAMERA_KEY, ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val output = cameraOutput
            cameraOutput = null
            if (output != null) {
                cameraInput = output.takeImage(result.resultCode == RESULT_OK)
                if (cameraInput != null) {
                    cameraExpiry = lifecycleScope.launch {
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
        locationPermissionLauncher = activityResultRegistry.register(
            LOCATION_PERMISSION_KEY,
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { grants ->
            endPermissionFlow()
            locationPermissionGate.receive(grants)
            refreshNavigation()
        }
        ContextCompat.registerReceiver(
            this, deviceLockEvents, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_PRESENT)
            }, ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        content = ComposeView(this).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                val state by vaultController.state.collectAsState()
                val covered by vaultController.curtainVisible.collectAsState()
                val visible by navigation.visible.collectAsState()
                val present = initialized && foregroundReady
                val privateRoute = visible.route.takeIf { canShowPrivate(state, covered) }
                val binding = (state as? VaultState.Open)?.let { open ->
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
                val dark = when (settings?.portable?.resolvedThemeMode()) {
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
                val allowJournalScreenshots = data?.saving == false && settings?.needsIdentity == false &&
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
                        state is VaultState.Open -> suppressAutoUnlock = false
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
                                        route, binding, data, feedPosition, profileScroll,
                                        tagNavigation, statisticsPosition, mapCameras, mapTiles,
                                    )
                                }
                            },
                        )
                        if (privateVisible) restoreCompletion?.let { counts ->
                            RestoreCompletionDialog(counts) { restoreCompletion = null }
                        }
                    }
                }
            }
        }
        curtain = View(this).apply {
            val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            setBackgroundColor((if (dark) KladdeDarkColors else KladdeLightColors).canvas.toArgb())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = true
        }
        setContentView(FrameLayout(this).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(curtain, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        })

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

    internal fun openPrivatePicker(intent: Intent, accept: (ActivityResult) -> Unit): Boolean {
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

    internal fun chooseReadableExport(scope: ExportApproval): Boolean {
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
        authJob = lifecycleScope.launch {
            val prompt = suspend {
                val result = AndroidDeviceCredential.authenticate(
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
                GenerationRecovery.RESTORED -> if (reopened is VaultState.Open) {
                    navigation.resetAfterRestore()
                    restoreCompletion = verifiedRestoreCounts
                }
                GenerationRecovery.ROLLED_BACK -> {
                    navigation.resetAfterRestore()
                    val message = if (reopened == VaultState.New) R.string.restore_install_rolled_back_new
                    else R.string.restore_install_rolled_back
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
                else -> Unit
            }
            restoreNotice = null
            verifiedRestoreCounts = null
        }
    }

    internal fun retry() {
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
    ): Boolean = initialized && foregroundReady && !presentationFailed && !covered &&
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

    internal fun lockNow(preserveCameraHandoff: Boolean = false) {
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

    private fun queueVaultTransition(work: () -> Unit, complete: (Boolean) -> Unit = {}) {
        check(vaultEvents.trySend {
            val success = try {
                work()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            complete(success)
        }.isSuccess)
    }

    internal inline fun launchPermissionFlow(launch: () -> Unit) {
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

    private fun presentWindow(present: Boolean, showingPrivate: Boolean, blockScreenshots: Boolean) {
        if (!present) return
        if (!showingPrivate || blockScreenshots) window.addFlags(FLAG_SECURE)
        revealOnDraw?.removeListener()
        revealOnDraw = content.doOnPreDraw {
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

    internal fun editSettings(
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

    internal fun visitActions(binding: OwnerSettingsSession) = AndroidVisitOwnerActions(
        applicationContext, binding.database, binding.vault, binding.sourceConsent, binding.visits,
    ) {
        ownerSettings.get() === binding && binding.vault.isOpen &&
            binding.sourceConsent.status(JournalSource.VISITS).access != SourceAccess.DISABLED
    }

    internal fun startVisits() = editSettings(failure = R.string.visit_status_unavailable) { binding ->
        binding.visitStatus.value = visitActions(binding).startAfterOwnerOptIn()
    }

    internal fun clearSavedVisits() = editSettings(failure = R.string.visit_status_unavailable) {
        it.visits.clearConfirmedVisits()
    }

    internal fun changeSource(source: JournalSource, enabled: Boolean) {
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
                val stopped = try {
                    visitActions(binding).stopFromOwner()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                val disabled = binding.sourceConsent.setEnabled(source, false)
                binding.visitStatus.value = if (stopped && disabled) VisitCollectionStatus.OFF
                    else VisitCollectionStatus.SINK_UNAVAILABLE
                check(stopped && disabled)
            }
        }
    }

    internal fun requestSourcePermissions(source: JournalSource) {
        val permissions = platformSources.requestablePermissions(source)
        if (permissions.isEmpty()) return
        launchSourceAccessChange(source) { sourcePermissions.launch(permissions) }
    }

    internal fun openSourceSettings(source: JournalSource) {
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

    private fun launchSourceAccessChange(source: JournalSource, launch: () -> Unit) {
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

    internal fun chooseOwnerPhoto(name: String) {
        val defaultName = getString(R.string.label_me)
        editSettings(
            failure = R.string.settings_photo_failed,
            afterSaving = { binding ->
                photoPickerUnavailable = false
                val generation = binding.vault.generationId
                val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                val launched = openPrivatePicker(picker) { result ->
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

    internal fun startVoice(binding: OwnerSettingsSession, route: KladdeRoute, controller: ComposerController) {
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

    internal fun chooseDraftPhotos(binding: OwnerSettingsSession, route: KladdeRoute, draftId: DraftId): Boolean {
        if (pickedDraftPhotos != null || !isCurrentEntryRoute(binding, route)) return false
        val generation = binding.vault.generationId
        val placeholder = (route == KladdeRoute.Home || route == KladdeRoute.Composer) &&
            binding.newComposer.isNewPhotoPlaceholder(draftId)
        val request = PhotoIntake(binding.database, binding.vault).begin(draftId, PhotoSource.PICKER) ?: return false
        val launched = openPrivatePicker(PhotoPicker.intent()) { result ->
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

    internal fun clearPickedDraftPhotos() {
        pickedDraftPhotos?.dispose()
        pickedDraftPhotos = null
    }

    internal fun openDraftCamera(binding: OwnerSettingsSession, route: KladdeRoute, draftId: DraftId): Boolean {
        if (draftCamera != null || cameraOutput != null || cameraInput != null ||
            !isCurrentEntryRoute(binding, route)
        ) return false
        draftCamera = DraftCameraConsent(binding, route, draftId)
        return true
    }

    internal fun launchDraftCamera(active: DraftCameraConsent) {
        if (draftCamera !== active || !isCurrentEntryRoute(active.binding, active.route)) return
        draftCamera = null
        val generation = active.binding.vault.generationId
        val route = active.route
        val draft = active.draft
        val output = try {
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
                val request = if (binding != null && binding.vault.generationId == generation &&
                    isCurrentEntryRoute(binding, route) && pickedDraftPhotos == null
                ) {
                    PhotoIntake(binding.database, binding.vault).begin(draft, PhotoSource.CAMERA)
                } else null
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

    internal fun clearCameraHandoff() {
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

    internal suspend fun requestDraftLocation(
        binding: OwnerSettingsSession,
        route: KladdeRoute,
    ): CurrentLocationResult {
        if (pendingDraftLocation != null || !isCurrentEntryRoute(binding, route)) return CurrentLocationResult.Failed
        if (CurrentLocationAccess.hasForegroundPermission(this)) {
            return CurrentLocationAccess.readCurrent(this)
        }
        val generation = binding.vault.generationId
        val accepted = locationPermissionGate.begin { grants ->
            val current = ownerSettings.get()
            if (current == null || current.vault.generationId != generation || !isCurrentEntryRoute(current, route)) {
                return@begin
            }
            val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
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


    internal fun openPersonPhotoPicker(personId: String) {
        val binding = ownerSettings.get() ?: return
        val route = KladdeRoute.PersonDetail(personId)
        if (!isCurrentEntryRoute(binding, route)) return
        val generation = binding.vault.generationId
        val picker = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        val launched = openPrivatePicker(picker) { result ->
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
            key("owner_identity_setup") {
                KladdeScreenContainer(title = stringResource(R.string.settings_identity_title)) {
                    val avatar by ownerAvatar(binding.database.media, owner?.avatarId)
                    OwnerIdentitySetupScreen(
                        owner, avatar, data.saving, data.error ?: R.string.settings_photo_failed.takeIf { photoPickerUnavailable },
                        onComplete = { name -> editSettings { it.repository.completeOnboarding(name, defaultName) } },
                        onChoosePhoto = ::chooseOwnerPhoto,
                        onRemovePhoto = {
                            owner?.avatarId?.let { id ->
                                editSettings(failure = R.string.settings_photo_failed) { it.database.media.unlink(MediaOwner.Profile, id) }
                            }
                        },
                    )
                }
            }
            return
        }
        var editingProfileIdentity by remember(binding, route) { mutableStateOf<Any?>(null) }
        val isEditingProfile = route == KladdeRoute.Profile && editingProfileIdentity != null
        val paneKey: Any = if (isEditingProfile) "profile_edit_identity" else route
        val paneTitleRes = if (isEditingProfile) R.string.profile_edit_identity else route.paneTitleRes()
        key(paneKey) {
            KladdeScreenContainer(title = stringResource(paneTitleRes)) {
                fun openSavedHistory(filters: SearchFilters) {
                    if (!isCurrentEntryRoute(binding, route)) return
                    binding.search.openWithFilters(filters)
                    navigation.navigate(KladdeRoute.Search)
                }
                var moodPanel by remember(binding, route, feedPosition) { mutableStateOf<SavedMoodPanel?>(null) }
                val moodScope = rememberCoroutineScope()
                fun canUseMood() = moodScope.isActive && isCurrentEntryRoute(binding, route)
                fun openStoredMood(entryId: String?, savedDay: String) {
                    if (!canUseMood() || moodPanel != null) return
                    val day = runCatching { LocalDate.parse(savedDay) }.getOrNull() ?: return
                    moodPanel = if (entryId == null) SavedMoodPanel.Day(day) else SavedMoodPanel.Recorded(day, entryId)
                }
                val moodOverlay: @Composable () -> Unit = {
                    moodPanel?.let { shown ->
                        val moods = remember(binding) { MoodRepository(binding.database.moodDao()) }
                        SavedMoodPanelSheet(
                            shown, moods, config.portable.use24HourClockOverride,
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
                    KladdeRoute.Home, KladdeRoute.Composer ->
                        HomeComposerRouteHost(route, binding, config, owner, feedPosition, mapTiles, ::openStoredMood, moodOverlay)
                    KladdeRoute.Calendar -> CalendarRouteHost(route, binding, config, ::openSavedHistory)
                    is KladdeRoute.DayDetail ->
                        DayDetailRouteHost(route, binding, config, owner, mapTiles, ::openStoredMood, moodOverlay)
                    KladdeRoute.Search -> SearchRouteHost(route, binding, config)
                    is KladdeRoute.EntryDetail, is KladdeRoute.EntryRecording ->
                        EntryDetailRouteHost(route, binding, config, owner, mapTiles, ::openStoredMood, moodOverlay)
                    is KladdeRoute.EntryEdit -> key(binding, route) { EditDestination(route, binding, config.portable, mapTiles) }
                    is KladdeRoute.EntryReply -> key(binding, route) { ReplyDestination(route, binding, config.portable, mapTiles) }
                    KladdeRoute.Settings -> SettingsRouteHost(route, binding, data, config)
                    KladdeRoute.Backup -> BackupRouteHost(route, binding, config)
                    KladdeRoute.Export -> ExportRouteHost(binding, config)
                    KladdeRoute.RemindersSettings -> RemindersRouteHost(binding, config)
                    KladdeRoute.SourcesSettings -> SourcesSettingsRouteHost(binding, data)
                    KladdeRoute.Profile -> ProfileRouteHost(
                        route, binding, data, config, owner, defaultName, profileScroll, ::openSavedHistory, ::openStoredMood, moodOverlay,
                        editingProfileIdentity, { editingProfileIdentity = it },
                    )
                    KladdeRoute.OnThisDay -> OnThisDayRouteHost(route, binding, config)
                    KladdeRoute.Statistics -> StatisticsRouteHost(route, binding, config, statisticsPosition, ::openSavedHistory)
                    KladdeRoute.PeopleDirectory -> PeopleDirectoryRouteHost(binding)
                    is KladdeRoute.PersonDetail -> PersonDetailRouteHost(route, binding, config, ::openStoredMood, moodOverlay)
                    KladdeRoute.TagDirectory -> TagDirectoryRouteHost(route, binding, tagNavigation)
                    is KladdeRoute.TagDetail ->
                        TagDetailRouteHost(route, binding, config, owner, tagNavigation, ::openStoredMood, moodOverlay)
                    KladdeRoute.Bookmarks -> BookmarksRouteHost(route, binding, config, owner, ::openStoredMood, moodOverlay)
                    is KladdeRoute.MapView -> MapRouteHost(route, binding, config, mapCameras, mapTiles)
                    is KladdeRoute.EntryPhoto -> EntryPhotoRouteHost(route, binding)
                    KladdeRoute.Restore -> RestoreRouteHost(route, binding)
                    else -> UnavailableRouteScreen(route, navigation::back)
                }
            }
        }
    }

    internal fun publicRestoreState(): VaultState? {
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
        restoreAuthentication = lifecycleScope.launch {
            val result = AndroidDeviceCredential.authenticate(
                activity = this@MainActivity,
                title = getString(R.string.guard_restore),
                subtitle = getString(R.string.action_unlock),
            )
            if (publicRestoreState() == state) {
                if (result == AuthResult.Success) authorizedPublicRestore = state to document
                else restoreAuthenticationError = true
            }
            finishPublicRestoreSelection()
        }
    }

    internal fun closePublicRestore() {
        restoreAuthentication?.cancel()
        waitingPublicRestore = null
        authorizedPublicRestore = null
        restoreDocument = null
        restoreAuthenticationError = false
        publicRestorePickerPending = false
        publicRestore = false
    }


    internal fun restoreActions(firstJournal: Boolean, backUpFirst: (() -> Unit)? = null) =
        RestoreReplacementActions(firstJournal, backUpFirst, restoreCoordinator::review, ::submitReplacement)

    private fun submitReplacement(review: ReplacementReview): Boolean {
        if (restoringReplacement?.isActive == true || authJob?.isActive == true || !foregroundReady) return false
        val previous = review.previous?.generationId
        if (previous == null && publicRestoreState() != VaultState.New) return false
        if (previous != null && (navigation.visible.value.route != KladdeRoute.Restore ||
            ownerSettings.get()?.vault?.generationId != previous)
        ) return false
        fun current(): Boolean {
            if (isDestroyed || !foregroundReady || presentationFailed) return false
            return when (val vault = vaultController.state.value) {
                VaultState.New -> previous == null && publicRestore
                is VaultState.Open -> vault.session.generationId == previous &&
                    navigation.visible.value.route == KladdeRoute.Restore
                is VaultState.Locked -> vault.generationId == previous
                else -> false
            }
        }
        restoringReplacement = lifecycleScope.launch {
            try {
                val result = restoreCoordinator.install(review, ::current) {
                    val answer = AndroidDeviceCredential.authenticate(
                        activity = this@MainActivity,
                        title = getString(if (previous == null) R.string.restore_install_confirm_new else R.string.restore_install_confirm_replace),
                        subtitle = getString(R.string.action_unlock),
                    )
                    if (answer != AuthResult.Success) answer else {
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
                val message = when (result) {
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


    internal fun isCurrentEntryRoute(binding: OwnerSettingsSession, route: KladdeRoute): Boolean =
        ownerSettings.get() === binding && canShowPrivate() && navigation.visible.value.route == route

    companion object {
        const val EXTRA_TARGET_ID = "com.kladde.app.extra.TARGET_ID"
        private const val SAVED_NAVIGATION = "kladde.navigation"
        private const val PICKER_KEY = "kladde.private-picker"
        private const val CAMERA_KEY = "kladde.stock-camera"
        private const val LOCATION_PERMISSION_KEY = "kladde.location-permission"
        private const val PERMISSION_FLOW_GRACE_MS = 2 * 60 * 1000L
    }
}
